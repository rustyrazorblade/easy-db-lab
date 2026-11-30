package com.rustyrazorblade.easydblab.providers.docker

import com.github.dockerjava.api.DockerClient
import com.github.dockerjava.api.async.ResultCallback
import com.github.dockerjava.api.command.BuildImageResultCallback
import com.github.dockerjava.api.command.CreateContainerCmd
import com.github.dockerjava.api.command.CreateContainerResponse
import com.github.dockerjava.api.command.InspectContainerResponse
import com.github.dockerjava.api.command.PullImageResultCallback
import com.github.dockerjava.api.exception.DockerClientException
import com.github.dockerjava.api.model.AccessMode
import com.github.dockerjava.api.model.Bind
import com.github.dockerjava.api.model.BuildResponseItem
import com.github.dockerjava.api.model.Frame
import com.github.dockerjava.api.model.HostConfig
import com.github.dockerjava.api.model.Image
import com.github.dockerjava.api.model.PullResponseItem
import com.github.dockerjava.api.model.Volume
import com.rustyrazorblade.easydblab.Context
import com.rustyrazorblade.easydblab.common.messageOrString
import com.rustyrazorblade.easydblab.common.runCleaningUpOnFailure
import com.rustyrazorblade.easydblab.containers.Containers
import com.rustyrazorblade.easydblab.docker.ContainerExecutor
import com.rustyrazorblade.easydblab.docker.ContainerIOManager
import com.rustyrazorblade.easydblab.docker.ContainerStateMonitor
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.causeChain
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.providers.docker.DockerBuildRetry
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import java.io.IOException
import java.io.PipedInputStream
import java.time.Duration
import kotlin.io.path.createTempDirectory

// Interface for Docker client operations to improve testability
interface DockerClientInterface {
    fun listImages(
        name: String,
        tag: String,
    ): List<Image>

    /**
     * Pulls [name]:[tag], reporting progress to [callback], and returns once the pull is complete.
     *
     * @throws DockerException when the daemon cannot be reached or the pull fails in transport
     */
    fun pullImage(
        name: String,
        tag: String,
        callback: PullImageResultCallback,
    )

    /**
     * Builds an image from the Dockerfile in [contextDir], pulling its base first, and tags it [imageTag].
     *
     * @param onOutput receives each line of build output, for logging
     * @return the built image's ID
     */
    fun buildImage(
        contextDir: File,
        imageTag: String,
        onOutput: (String) -> Unit,
    ): String

    fun createContainer(imageTag: String): ContainerCreationCommand

    fun attachContainer(
        containerId: String,
        stdin: PipedInputStream,
        callback: ResultCallback.Adapter<Frame>,
    )

    fun startContainer(containerId: String)

    fun inspectContainer(containerId: String): InspectContainerResponse

    fun removeContainer(
        containerId: String,
        removeVolumes: Boolean,
    )
}

/**
 * The one adapter from [DockerClientInterface] to docker-java, and the seam where its transport
 * failures get a Docker type.
 *
 * docker-java's HTTP transport throws a socket failure (a missing socket, a stopped daemon, a
 * refused `DOCKER_HOST`) as a bare `RuntimeException` around the `IOException`, with nothing that
 * says Docker. Every call here rethrows that shape as the project [DockerException], naming the
 * operation, so the failure reads as Docker's wherever it surfaces and the Docker retry policy
 * still retries it. An answer from a running daemon (a 404 `NotFoundException`, a conflict) is
 * docker-java's own exception and passes through unchanged.
 *
 * @param endpoint the daemon address the client was built for (a `unix://` socket or a `tcp://`
 *   host), named in a transport failure because docker-java's own message names no path
 */
class DefaultDockerClient(
    private val dockerClient: DockerClient,
    private val endpoint: String? = null,
) : DockerClientInterface {
    override fun listImages(
        name: String,
        tag: String,
    ): List<Image> = dockerTransport("list images $name:$tag") { dockerClient.listImagesCmd().withReferenceFilter("$name:$tag").exec() }

    override fun pullImage(
        name: String,
        tag: String,
        callback: PullImageResultCallback,
    ) {
        dockerTransport("pull image $name:$tag") {
            val pullCommand =
                if (tag.isNotBlank()) {
                    dockerClient.pullImageCmd(name).withTag(tag)
                } else {
                    dockerClient.pullImageCmd(name)
                }
            // The pull streams on docker-java's own thread; its transport failure surfaces from the await.
            pullCommand.exec(callback).awaitCompletion()
        }
    }

    override fun buildImage(
        contextDir: File,
        imageTag: String,
        onOutput: (String) -> Unit,
    ): String =
        dockerTransport("build image $imageTag") {
            dockerClient
                .buildImageCmd(contextDir)
                .withTags(setOf(imageTag))
                .withPull(true)
                .exec(
                    object : BuildImageResultCallback() {
                        override fun onNext(item: BuildResponseItem) {
                            item.stream
                                ?.trimEnd()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let(onOutput)
                            super.onNext(item)
                        }
                    },
                ).awaitImageId()
        }

    override fun createContainer(imageTag: String): ContainerCreationCommand =
        ContainerCreationCommand(dockerClient.createContainerCmd(imageTag)) { create ->
            dockerTransport("create container from $imageTag", create)
        }

    override fun attachContainer(
        containerId: String,
        stdin: PipedInputStream,
        callback: ResultCallback.Adapter<Frame>,
    ) {
        dockerTransport("attach to container $containerId") {
            dockerClient
                .attachContainerCmd(containerId)
                .withStdIn(stdin)
                .withStdOut(true)
                .withStdErr(true)
                .withFollowStream(true)
                .exec(callback)
        }
    }

    override fun startContainer(containerId: String) {
        dockerTransport("start container $containerId") { dockerClient.startContainerCmd(containerId).exec() }
    }

    override fun inspectContainer(containerId: String): InspectContainerResponse =
        dockerTransport("inspect container $containerId") { dockerClient.inspectContainerCmd(containerId).exec() }

    override fun removeContainer(
        containerId: String,
        removeVolumes: Boolean,
    ) {
        dockerTransport("remove container $containerId") {
            dockerClient
                .removeContainerCmd(containerId)
                .withRemoveVolumes(removeVolumes)
                // A container that outlived its wait is still running; it is killed, not left behind.
                .withForce(true)
                .exec()
        }
    }

    /**
     * Runs one docker-java [call], rethrowing a transport failure (a `RuntimeException` around an
     * `IOException`, which is how docker-java reports a socket it cannot reach) as a [DockerException]
     * that names the [operation] and the [endpoint] and keeps the socket failure as its cause.
     * Anything else passes through.
     */
    private fun <T> dockerTransport(
        operation: String,
        call: () -> T,
    ): T =
        runCatching(call).getOrElse { e ->
            // Only the bare RuntimeException wrapper is the transport. A subclass (DockerClientException
            // around a local IOException, such as a build context it could not read) is not the daemon,
            // and anything else, an Error included, passes through as it was thrown.
            if (e.javaClass != RuntimeException::class.java) throw e
            val io = e.cause as? IOException ?: throw e
            val at = endpoint?.let { " at $it" }.orEmpty()
            throw DockerException("Docker could not $operation$at: ${io.messageOrString()}", e)
        }
}

/**
 * Builder for a container creation, so the command layer never holds a docker-java command type.
 *
 * @param runCreate runs the create call; [DefaultDockerClient] passes its transport seam, so a
 *   daemon that cannot be reached fails as a [DockerException]
 */
class ContainerCreationCommand(
    private val command: CreateContainerCmd,
    private val runCreate: (() -> CreateContainerResponse) -> CreateContainerResponse = { it() },
) {
    fun withCmd(commands: List<String>): ContainerCreationCommand {
        command.withCmd(commands)
        return this
    }

    fun withEnv(env: Array<String>): ContainerCreationCommand {
        // Spread operator is required to pass array to vararg parameter
        @Suppress("SpreadOperator")
        command.withEnv(*env)
        return this
    }

    fun withStdinOpen(open: Boolean): ContainerCreationCommand {
        command.withStdinOpen(open)
        return this
    }

    fun withVolumes(volumes: List<Volume>): ContainerCreationCommand {
        command.withVolumes(volumes)
        return this
    }

    fun withHostConfig(config: HostConfig): ContainerCreationCommand {
        command.withHostConfig(config)
        return this
    }

    fun withWorkingDir(dir: String): ContainerCreationCommand {
        require(dir.isNotBlank()) { "Working directory cannot be blank" }
        command.withWorkingDir(dir)
        return this
    }

    fun exec(): CreateContainerResponse = runCreate { command.exec() }
}

// Utility for getting user ID, extracted for testability
interface UserIdProvider {
    fun getUserId(): Int
}

class DefaultUserIdProvider : UserIdProvider {
    override fun getUserId(): Int {
        val idQuery =
            ProcessBuilder("id", System.getProperty("user.name"))
                .start()
                .inputStream
                .bufferedReader()
                .readLine()
        val matches = "uid=(\\d*)".toRegex().find(idQuery)

        return matches?.groupValues?.get(1)?.toInt() ?: 0
    }
}

data class VolumeMapping(
    val source: String,
    val destination: String,
    val mode: AccessMode,
) {
    companion object {
        val log = KotlinLogging.logger {}
    }

    init {
        require(source.isNotBlank()) { "Volume source path cannot be blank" }
        require(destination.isNotBlank()) { "Volume destination path cannot be blank" }
        log.info { "Creating volume mapping $source to $destination, mode: $mode" }
    }
}

/**
 * Main class for Docker container operations.
 *
 * This class provides a high-level interface for running Docker containers with
 * support for volumes, environment variables, and flexible output handling.
 *
 * The class has been refactored to support:
 * - Modular output handling (console, logger, buffer, custom)
 * - Better testability through dependency injection
 * - Background execution with proper output management
 * - Cleaner separation of concerns
 *
 * Example usage:
 * ```kotlin
 * // Create a Docker instance with console output
 * val docker = Docker(context, dockerClient)
 *
 * // Add volumes and environment variables
 * docker.addVolume(VolumeMapping("/host/path", "/container/path", AccessMode.rw))
 *       .addEnv("MY_VAR=value")
 *
 * // Run a container
 * val result = docker.runContainer(
 *     Containers.UBUNTU,
 *     mutableListOf("echo", "Hello World"),
 *     "/workspace"
 * )
 * ```
 *
 * For background execution with logger output:
 * ```kotlin
 * val docker = DockerFactory.createLoggerDocker(context, dockerClient)
 * // Container output will go to the logger instead of console
 * ```
 *
 * @param context The execution context
 * @param dockerClient The Docker client interface for container operations
 * @param userIdProvider Provider for getting the current user ID (for permissions)
 * @param buildRetryConfig the retry policy for an image build; tests pass the production policy
 *   with a short backoff
 * Events are emitted via the EventBus for user-facing output.
 */
class Docker(
    val context: Context,
    private val dockerClient: DockerClientInterface,
    private val userIdProvider: UserIdProvider = DefaultUserIdProvider(),
    private val buildRetryConfig: RetryConfig = DockerBuildRetry.config<Unit>(),
) : KoinComponent {
    private val eventBus: EventBus by inject()

    companion object {
        private const val CONTAINER_ID_DISPLAY_LENGTH = 12
        private const val BUILD_OUTPUT_TAIL_LINES = 30
        private val DEFAULT_MAX_WAIT_TIME = Duration.ofMinutes(10)

        val log = KotlinLogging.logger {}
    }

    private val volumes = mutableListOf<VolumeMapping>()
    private val env = mutableListOf<String>()

    fun addVolume(vol: VolumeMapping): Docker {
        require(vol.source.isNotBlank()) { "Volume source path cannot be blank" }
        require(vol.destination.isNotBlank()) { "Volume destination path cannot be blank" }
        log.info { "adding volume: $vol" }
        volumes.add(vol)
        return this
    }

    fun addEnv(envList: String): Docker {
        require(envList.isNotBlank()) { "Environment variable cannot be blank" }
        env.add(envList)
        return this
    }

    fun exists(
        name: String,
        tag: String,
    ): Boolean {
        val result = dockerClient.listImages(name, tag)
        return result.isNotEmpty()
    }

    /**
     * Pulls [container]'s image. A daemon that cannot be reached fails as the client seam's
     * [DockerException]; an answer from the daemon (an unknown image, a failed pull) is wrapped here.
     */
    internal fun pullImage(container: Containers) {
        try {
            return pullImage(container.containerName, container.tag)
        } catch (e: com.github.dockerjava.api.exception.DockerException) {
            throw DockerException("Error pulling image ${container.containerName}:${container.tag}", e)
        } catch (e: DockerClientException) {
            throw DockerException("Error pulling image ${container.containerName}:${container.tag}", e)
        }
    }

    /**
     * Tag is required here, otherwise we pull every tag
     * and that isn't fun
     */
    private fun pullImage(
        name: String,
        tag: String,
    ) {
        require(name.isNotBlank()) { "Image name cannot be blank" }
        require(tag.isNotBlank()) { "Image tag cannot be blank" }
        log.debug { "Creating pull object" }

        val callback =
            object : PullImageResultCallback() {
                override fun awaitStarted(): ResultCallback.Adapter<PullResponseItem>? {
                    log.info { "Pulling image $name" }
                    return super.awaitStarted()
                }

                override fun onNext(item: PullResponseItem?) {
                    item?.progressDetail?.let { detail ->
                        val current = detail.current
                        val total = detail.total
                        if (current != null && total != null) {
                            eventBus.emit(Event.Docker.ImagePulling(current, total))
                        }
                    }
                    return super.onNext(item)
                }
            }

        dockerClient.pullImage(name, tag, callback)

        log.info { "Finished pulling $name" }
    }

    /**
     * Builds [dockerfile] into an image tagged [imageTag], using an otherwise empty build context.
     *
     * A build whose content lease the daemon deleted under it (an image prune running at the same
     * time, see [DockerBuildRetry]) is run again; any other failure is not.
     *
     * @throws DockerException if the build fails, carrying the tail of the last attempt's output
     */
    fun buildImage(
        dockerfile: String,
        imageTag: String,
    ) {
        require(imageTag.isNotBlank()) { "Image tag cannot be blank" }
        eventBus.emit(Event.Docker.ImageBuilding(imageTag))

        val contextDir = createTempDirectory("easy-db-lab-image-").toFile()
        try {
            File(contextDir, "Dockerfile").writeText(dockerfile)
            buildWithRetry(contextDir, imageTag)
        } finally {
            contextDir.deleteRecursively()
        }
        eventBus.emit(Event.Docker.ImageBuilt(imageTag))
    }

    /**
     * Runs [buildOnce] under [buildRetryConfig]. Each retry is printed with the attempt it starts
     * and the budget, since a build that takes longer than usual should say why. The last failure
     * names its attempt but not the budget: a failure that is not retried has no attempts left.
     */
    private fun buildWithRetry(
        contextDir: File,
        imageTag: String,
    ) {
        val maxAttempts = buildRetryConfig.maxAttempts
        var attempts = 0
        val retry =
            Retry.of("docker-build-$imageTag", buildRetryConfig).also {
                it.eventPublisher.onRetry { event ->
                    log.warn(event.lastThrowable) { "Docker build of $imageTag lost its content lease; retrying" }
                    println(
                        "Docker build of $imageTag lost its content lease (an image prune may have run at the same " +
                            "time); retrying, attempt ${event.numberOfRetryAttempts + 1} of $maxAttempts",
                    )
                }
            }
        // The project DockerException is checked, so only the checked decorator retries it.
        Retry
            .decorateCheckedRunnable(retry) {
                attempts++
                buildOnce(contextDir, imageTag, "attempt $attempts")
            }.run()
    }

    /**
     * One build attempt; a failure names the [attempt] and carries the tail of this attempt's
     * output only. docker-java reports an interrupted wait as `DockerClientException("", e)` and
     * clears the thread's interrupt flag, so the flag is set again here before the failure leaves.
     */
    private fun buildOnce(
        contextDir: File,
        imageTag: String,
        attempt: String,
    ) {
        val output = ArrayDeque<String>()
        try {
            dockerClient.buildImage(contextDir, imageTag) { line ->
                log.debug { "[build $imageTag] $line" }
                output.addLast(line)
                if (output.size > BUILD_OUTPUT_TAIL_LINES) output.removeFirst()
            }
        } catch (e: com.github.dockerjava.api.exception.DockerException) {
            throw DockerException(buildFailure(imageTag, attempt, output), e)
        } catch (e: DockerClientException) {
            if (e.causeChain().any { it is InterruptedException }) Thread.currentThread().interrupt()
            throw DockerException(buildFailure(imageTag, attempt, output), e)
        }
    }

    private fun buildFailure(
        imageTag: String,
        attempt: String,
        output: Collection<String>,
    ): String = "Error building image $imageTag ($attempt). Last build output:\n${output.joinToString("\n").ifEmpty { "(none)" }}"

    fun runContainer(
        container: Containers,
        command: MutableList<String>,
        workingDirectory: String,
        maxWaitTime: Duration = DEFAULT_MAX_WAIT_TIME,
    ): Result<String> {
        if (!exists(container.containerName, container.tag)) {
            pullImage(container)
        }

        return runContainer(container.imageWithTag, command, workingDirectory, maxWaitTime)
    }

    /**
     * Run a Docker container with the specified configuration.
     *
     * This method executes a container with the given image, command, and working directory.
     * It handles the complete lifecycle: creation, attachment, execution, and cleanup.
     *
     * The output is handled through the configured OutputHandler, allowing for:
     * - Console output (default)
     * - Logger output (for background execution)
     * - Buffered output (for testing)
     * - Custom output handling
     *
     * @param imageTag The Docker image tag to use (e.g., "ubuntu:latest")
     * @param command The command to execute in the container
     * @param workingDirectory The working directory inside the container
     * @return Result containing the stdout output on success, or an exception on failure
     * @throws IllegalArgumentException if imageTag is blank or command is empty
     */
    internal fun runContainer(
        imageTag: String,
        command: MutableList<String>,
        workingDirectory: String,
        maxWaitTime: Duration = DEFAULT_MAX_WAIT_TIME,
    ): Result<String> {
        require(imageTag.isNotBlank()) { "Image tag cannot be blank" }
        require(command.isNotEmpty()) { "Command list cannot be empty" }

        // Use a buffered handler to capture output for the return value
        val bufferedHandler = BufferedOutputHandler()

        val dockerCommandBuilder = dockerClient.createContainer(imageTag)

        // Get user ID using the injected provider for testability
        val userId = userIdProvider.getUserId()
        log.debug { "user id: $userId" }
        check(userId > 0) { "User ID must be positive, got: $userId" }

        env.add("HOST_USER_ID=$userId")

        log.info {
            "Starting docker container with command $command and environment variables: $env"
        }

        dockerCommandBuilder
            .withCmd(command)
            .withEnv(env.toTypedArray())
            .withStdinOpen(true)

        if (volumes.isNotEmpty()) {
            setupVolumes(dockerCommandBuilder)
        }

        if (workingDirectory.isNotEmpty()) {
            eventBus.emit(Event.Docker.ExecutionWorkDir(workingDirectory))
            bufferedHandler.handleMessage("Setting working directory inside container to $workingDirectory")
            dockerCommandBuilder.withWorkingDir(workingDirectory)
        }

        val dockerContainer = dockerCommandBuilder.exec()
        val containerId = dockerContainer.id.substring(0, CONTAINER_ID_DISPLAY_LENGTH)
        eventBus.emit(Event.Docker.ExecutionStarting(imageTag, containerId))
        bufferedHandler.handleMessage("Starting $imageTag container ($containerId)")

        // Use the new modular components
        val ioManager = ContainerIOManager(dockerClient)
        val executor = ContainerExecutor(dockerClient)
        val stateMonitor = ContainerStateMonitor()

        // Attach to container and set up IO
        val framesRead = ioManager.attachToContainer(dockerContainer.id, true)

        log.info { "Starting container with command $command" }

        // Start container and wait for completion. The container is removed (forcibly, so one still
        // running past maxWaitTime is stopped too) however the wait ends; when the wait failed, a
        // failed cleanup is attached to its error instead of replacing it.
        val cleanUp = {
            ioManager.close()
            executor.removeContainer(dockerContainer.id)
        }
        val containerState =
            runCleaningUpOnFailure(cleanUp) {
                executor
                    .startAndWaitForCompletion(dockerContainer.id, maxWaitTime)
                    .also { stateMonitor.reportFinalState(it, framesRead) }
            }
        cleanUp()

        val returnCode = containerState.exitCodeLong?.toInt() ?: -1
        return if (returnCode == 0) {
            Result.success(bufferedHandler.stdout)
        } else {
            Result.failure(Exception("Non zero response returned."))
        }
    }

    // Extracted methods for better testability

    private fun setupVolumes(dockerCommandBuilder: ContainerCreationCommand) {
        val volumesList = mutableListOf<Volume>()
        val bindesList = mutableListOf<Bind>()

        volumes.forEach {
            val containerVolume = Volume(it.destination)
            volumesList.add(containerVolume)
            bindesList.add(Bind(it.source, containerVolume, it.mode))
        }

        dockerCommandBuilder
            .withVolumes(volumesList)
            // This api changed a little when docker-java was upgraded, they stopped proxying this call
            // now we have to explicitly set a host config and add the binds there
            .withHostConfig(HostConfig().withBinds(bindesList))
    }
}

class DockerException(
    message: String,
    cause: Throwable,
) : Exception(message, cause)
