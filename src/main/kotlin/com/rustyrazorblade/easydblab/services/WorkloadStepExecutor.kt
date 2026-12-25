package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.messageOrString
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.KitStoreLocations
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.File
import java.nio.file.Files

private val log = KotlinLogging.logger {}

internal fun interpolateStepVars(
    text: String,
    variables: Map<String, String>,
): String =
    text.replace(Constants.Kit.SHELL_VAR_PATTERN) { match ->
        val key = match.groupValues[1]
        val resolved = variables[key]
        if (resolved == null) {
            log.warn { "Unresolved step variable: \${$key}" }
        }
        resolved ?: match.value
    }

/**
 * A kit `shell` step exited non-zero. Carries the [exitCode] and the last lines of the script's
 * output, which [WorkloadStepExecutor] reports as [Event.Kit.ShellStepFailed].
 */
class ShellStepFailedException(
    val exitCode: Int,
    val outputTail: List<String>,
) : RuntimeException("shell step exited with code $exitCode")

/**
 * A kit `store-absent` step found the object it must not find, at [uri]. The message names the
 * object and ends with the kit's [hint], such as how to choose another backup name.
 */
class StoreObjectExistsException(
    val uri: String,
    val hint: String,
) : RuntimeException(listOf("$uri already exists in the store.", hint).filter { it.isNotBlank() }.joinToString(" "))

/**
 * A step that acts on every node of a type failed on some of them. Every node ran; [failures] maps
 * each failed node's alias to its error, in host order. The message gives the count and the first
 * [Constants.Scale.MAX_NAMED_IN_ERROR] nodes with their errors, then "and N more", so a step that
 * fails on a whole large cluster stays readable; [failures] keeps every node.
 */
class NodeStepFailedException(
    val action: String,
    val failures: List<Pair<String, Throwable>>,
) : RuntimeException(
        "$action failed on ${failures.size} node(s): " +
            failures.joinToString(
                "; ",
                limit = Constants.Scale.MAX_NAMED_IN_ERROR,
                truncated = "and ${failures.size - Constants.Scale.MAX_NAMED_IN_ERROR} more",
            ) { (alias, error) -> "$alias: ${error.messageOrString()}" },
    )

/**
 * The per-run context every step needs: the kit, the cluster state its node-targeting steps read,
 * the step variables and the two directories. Where helm and kubectl run is [ClusterTooling]'s
 * concern, so no host is carried here.
 *
 * @property kitDir the kit instance's directory, where shell steps run and relative files resolve
 * @property workspaceDir the cluster workspace, whose `bin/` wrappers and kubeconfig shell steps get
 */
data class StepExecutionContext(
    val kitName: String,
    val clusterState: ClusterState,
    val variables: Map<String, String>,
    val kitDir: File,
    val workspaceDir: File,
)

/**
 * Runs a kit's typed steps, in `install:` and in its lifecycle phases.
 *
 * Most steps act on the cluster through [ClusterTooling] or fabric8. A `shell` step runs on the
 * operator's machine through [KitProcessEnvironment], so it gets the workspace tool wrappers and
 * the absolute workspace kubeconfig. A `store-absent` step reads the kit's store through
 * [objectStore], so no kit needs a cloud's CLI to check it.
 */
class WorkloadStepExecutor(
    private val k8sService: K8sService,
    private val helmService: HelmService,
    private val kubectlService: KubectlService,
    private val nodeCommands: NodeCommandFanOut,
    private val eventBus: EventBus,
    private val kitProcessEnvironment: KitProcessEnvironment,
    private val objectStore: ObjectStoreFiles,
) {
    fun execute(
        steps: List<InstallStep>,
        phase: String,
        context: StepExecutionContext,
    ): Result<Unit> =
        runCatching {
            steps.forEachIndexed { index, step ->
                val stepType = step::class.simpleName ?: "Unknown"
                eventBus.emit(
                    Event.Kit.StepStarted(
                        kit = context.kitName,
                        phase = phase,
                        stepType = stepType,
                        stepIndex = index,
                    ),
                )
                executeStep(step, context).onFailure { error ->
                    eventBus.emit(
                        when (error) {
                            is ShellStepFailedException ->
                                Event.Kit.ShellStepFailed(
                                    kit = context.kitName,
                                    phase = phase,
                                    stepIndex = index,
                                    exitCode = error.exitCode,
                                    outputTail = error.outputTail,
                                )
                            else ->
                                Event.Kit.StepFailed(
                                    kit = context.kitName,
                                    phase = phase,
                                    stepType = stepType,
                                    stepIndex = index,
                                    error = error.messageOrString(),
                                )
                        },
                    )
                    throw error
                }
            }
        }

    private fun executeStep(
        step: InstallStep,
        ctx: StepExecutionContext,
    ): Result<Unit> =
        runCatching {
            fun interp(s: String) = interpolateStepVars(s, ctx.variables)

            when (step) {
                is InstallStep.HelmRepo -> {
                    helmService.repoAdd(name = interp(step.name), url = interp(step.url))
                }

                is InstallStep.Helm -> {
                    val valuesFile =
                        if (step.valuesFile.isNotEmpty()) {
                            File(ctx.kitDir, interp(step.valuesFile))
                        } else {
                            null
                        }
                    helmService.upgradeInstall(
                        release = interp(step.release),
                        chart = interp(step.chart),
                        namespace = interp(step.namespace),
                        version = step.version?.let { interp(it) },
                        values = step.values.mapKeys { (k, _) -> interp(k) }.mapValues { (_, v) -> interp(v) },
                        valuesFile = valuesFile,
                        createNamespace = true,
                        wait = step.wait,
                        // A timeout that interpolates to blank is unset, so helm keeps its own default.
                        timeout = step.timeout?.let { interp(it) }?.takeIf { it.isNotBlank() },
                    )
                }

                is InstallStep.HelmUninstall -> {
                    val release = interp(step.release)
                    val usedBy =
                        if (step.keepWhileAny.isBlank()) {
                            emptyList()
                        } else {
                            kubectlService.listInAllNamespaces(resource = interp(step.keepWhileAny))
                        }
                    if (usedBy.isEmpty()) {
                        helmService.uninstall(release = release, namespace = interp(step.namespace))
                    } else {
                        eventBus.emit(Event.Kit.HelmReleaseKept(kit = ctx.kitName, release = release, usedBy = usedBy))
                    }
                }

                is InstallStep.Namespace -> {
                    kubectlService.createNamespace(name = interp(step.name))
                }

                is InstallStep.Manifest -> {
                    val manifestFile = File(ctx.kitDir, interp(step.template))
                    require(manifestFile.isFile) {
                        "Manifest file not found: ${manifestFile.absolutePath}. Run 'install ${ctx.kitName}' first."
                    }
                    val content = if (step.interpolate) interp(manifestFile.readText()) else manifestFile.readText()
                    kubectlService.applyContent(yamlContent = content)
                }

                is InstallStep.ManifestUrl -> {
                    kubectlService.applyUrl(url = interp(step.url))
                }

                is InstallStep.Kustomize -> {
                    kubectlService.applyKustomize(url = interp(step.url))
                }

                is InstallStep.Wait -> {
                    kubectlService.wait(
                        kind = interp(step.kind),
                        name = interp(step.name),
                        condition = interp(step.condition),
                        namespace = step.namespace?.let { interp(it) } ?: "default",
                        timeout = interp(step.timeout),
                    )
                }

                is InstallStep.Delete -> {
                    val namespace = step.namespace?.let { interp(it) } ?: "default"
                    if (step.bySelector) {
                        kubectlService.deleteBySelector(
                            kinds = step.kinds.map { interp(it) },
                            selector = interp(step.selector),
                            namespace = namespace,
                        )
                    } else {
                        kubectlService.delete(
                            kind = interp(step.kind),
                            name = interp(step.name),
                            namespace = namespace,
                            ignoreNotFound = step.ignoreNotFound,
                        )
                    }
                }

                is InstallStep.PlatformPvs -> {
                    if (step.ifSet.isNotBlank() && ctx.variables[step.ifSet].isNullOrBlank()) {
                        log.info { "Skipping platform-pvs for ${ctx.kitName}: ${step.ifSet} is not set" }
                    } else {
                        val interpolated =
                            step.copy(
                                nodeType = interp(step.nodeType),
                                volumeClaimTemplateName = interp(step.volumeClaimTemplateName),
                                storageClass = interp(step.storageClass),
                            )
                        createPlatformPvs(interpolated, ctx, interp(step.storageSize))
                    }
                }

                is InstallStep.PlatformPvsDelete -> {
                    k8sService
                        .deleteLocalPersistentVolumes(
                            dbName = ctx.kitName,
                        ).getOrThrow()
                    val dbHosts = ctx.clusterState.hosts[ServerType.from(interp(step.nodeType))] ?: emptyList()
                    val dataPath = "${Constants.K8s.DB_MOUNT_PATH}/${ctx.kitName}"
                    throwForFailedNodes("Deleting $dataPath", nodeCommands.run(dbHosts, "sudo rm -rf $dataPath"))
                }

                is InstallStep.ConfigMap -> {
                    k8sService
                        .createConfigMap(
                            namespace = interp(step.namespace),
                            name = interp(step.name),
                            data = step.data.mapValues { (_, v) -> interp(v) },
                        ).getOrThrow()
                }

                is InstallStep.Label -> {
                    val nodeType = interp(step.nodeType)
                    val targetHosts =
                        ctx.clusterState.hosts[ServerType.from(nodeType)]
                            ?: error("No $nodeType nodes found for label step")
                    val labels = step.labels.mapKeys { (k, _) -> interp(k) }.mapValues { (_, v) -> interp(v) }
                    // One client for every node: the patches are API calls, not SSH round trips.
                    val outcomes = k8sService.labelNodes(targetHosts.map { it.alias }, labels)
                    throwForFailedNodes("Labelling the node", outcomes.toList())
                }

                is InstallStep.Exec -> {
                    k8sService
                        .execInPod(
                            namespace = interp(step.namespace),
                            podName = interp(step.pod),
                            command = step.command.map { interp(it) },
                        ).getOrThrow()
                }

                is InstallStep.Shell -> runShellStep(step, ctx)

                is InstallStep.StoreAbsent -> checkStoreAbsent(step, ctx, ::interp)
            }
        }

    /**
     * Runs a shell step from the kit directory with the step variables in its environment, the
     * workspace tool wrappers first on `PATH`, and the absolute workspace kubeconfig. Its
     * output (stdout and stderr, merged) is passed through to the console as it runs, and the
     * last [Constants.Kit.SHELL_STEP_OUTPUT_TAIL_LINES] lines are kept on the failure event for
     * structured consumers; the console already showed them, so its rendering does not repeat them.
     *
     * @throws ShellStepFailedException when the script exits non-zero
     * @throws IllegalStateException when the workspace kubeconfig is missing; the script never starts
     */
    private fun runShellStep(
        step: InstallStep.Shell,
        ctx: StepExecutionContext,
    ) {
        val tmpScript = Files.createTempFile("edl-step-", ".sh").toFile()
        try {
            tmpScript.writeText("#!/bin/bash\n${step.script}\n")
            tmpScript.setExecutable(true)
            val builder =
                ProcessBuilder(tmpScript.absolutePath)
                    .directory(ctx.kitDir)
                    .redirectInput(ProcessBuilder.Redirect.INHERIT)
                    .redirectErrorStream(true)
            val process = kitProcessEnvironment.applyTo(builder, ctx.workspaceDir, ctx.variables).start()
            val tail = ArrayDeque<String>(Constants.Kit.SHELL_STEP_OUTPUT_TAIL_LINES)
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    println(line)
                    if (tail.size == Constants.Kit.SHELL_STEP_OUTPUT_TAIL_LINES) tail.removeFirst()
                    tail.addLast(line)
                }
            }
            val exitCode = process.waitFor()
            if (exitCode != 0) throw ShellStepFailedException(exitCode, tail.toList())
        } finally {
            tmpScript.delete()
        }
    }

    /**
     * Creates the kit's local PVs with capacity [stepStorageSize], or the `STORAGE_SIZE` variable
     * when the step declares none. A blank capacity fails the step rather than reaching the API.
     */
    private fun createPlatformPvs(
        step: InstallStep.PlatformPvs,
        ctx: StepExecutionContext,
        stepStorageSize: String,
    ) {
        val serverType = ServerType.from(step.nodeType)
        val targetHosts =
            ctx.clusterState.hosts[serverType]
                ?: error("No ${step.nodeType} nodes found in cluster state for platform-pvs step")
        check(targetHosts.isNotEmpty()) { "No ${step.nodeType} nodes found in cluster state for platform-pvs step" }
        val count = step.count ?: targetHosts.size
        val storageSize = stepStorageSize.ifBlank { ctx.variables["STORAGE_SIZE"].orEmpty() }
        require(storageSize.isNotBlank()) {
            "platform-pvs step needs a storage-size or the STORAGE_SIZE variable"
        }
        val dataPath = "${Constants.K8s.DB_MOUNT_PATH}/${ctx.kitName}"
        // Ensure the local data directory exists on each target node before creating
        // the PV objects. platform-pvs-delete removes the directory on uninstall;
        // without this mkdir, a start after uninstall fails with "path does not exist"
        // when the pod tries to mount the local PV.
        throwForFailedNodes("Creating $dataPath", nodeCommands.run(targetHosts, "sudo mkdir -p $dataPath"))
        k8sService
            .createLocalPersistentVolumes(
                config =
                    PersistentVolumeConfig(
                        dbName = ctx.kitName,
                        localPath = dataPath,
                        count = count,
                        storageSize = storageSize,
                        storageClass = step.storageClass,
                        namespace = Constants.K8s.NAMESPACE,
                        volumeClaimTemplateName = step.volumeClaimTemplateName,
                        nodeType = step.nodeType,
                    ),
            ).getOrThrow()
    }

    /**
     * Fails when the kit's store already holds the object [StoreAbsent.path] names, under the
     * location the step picks, so a kit never overwrites a backup and gets a clear message instead
     * of the database's own error.
     *
     * @throws StoreObjectExistsException naming the object's URI and the step's hint
     */
    private fun checkStoreAbsent(
        step: InstallStep.StoreAbsent,
        ctx: StepExecutionContext,
        interp: (String) -> String,
    ) {
        val locations = KitStoreLocations.of(ctx.clusterState, ctx.kitName)
        val root =
            when (step.location) {
                InstallStep.StoreLocation.DATA -> locations.data
                InstallStep.StoreLocation.BACKUPS -> locations.backups
            }
        val path = root.resolve(interp(step.path))
        if (objectStore.fileExists(path)) throw StoreObjectExistsException(objectStore.uriOf(path), interp(step.hint))
    }

    /** Throws one [NodeStepFailedException] for the failed outcomes in [outcomes], if there are any. */
    private fun throwForFailedNodes(
        action: String,
        outcomes: List<Pair<String, Result<Unit>>>,
    ) {
        val failures = outcomes.mapNotNull { (alias, result) -> result.exceptionOrNull()?.let { alias to it } }
        if (failures.isNotEmpty()) throw NodeStepFailedException(action, failures)
    }
}
