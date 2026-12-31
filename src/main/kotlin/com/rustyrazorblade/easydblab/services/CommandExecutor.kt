package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.annotations.BindsWorkspace
import com.rustyrazorblade.easydblab.annotations.RequireDocker
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequireSSHKey
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.annotations.TriggerBackup
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedProfiles
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.providers.docker.DockerClientProvider
import com.rustyrazorblade.easydblab.proxy.ProxyAvailability
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import io.github.oshai.kotlinlogging.KotlinLogging
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject
import java.io.File
import java.util.ArrayDeque
import kotlin.system.exitProcess

/**
 * Service for executing commands with full lifecycle support.
 *
 * Provides two scheduling modes:
 * - [execute]: Execute a command immediately with full lifecycle. Use for mid-command delegation.
 * - [schedule]: Schedule a command to run after the current command's lifecycle completes.
 *
 * The full lifecycle includes:
 * 1. Requirement checks (@RequireProfileSetup, @RequireSSHKey, @RequireDocker, @RequiresProxy)
 * 2. Pre-execute hooks (@PreExecute)
 * 3. Command execution
 * 4. Post-execute hooks (@PostExecute)
 * 5. Post-success actions (@TriggerBackup)
 */
interface CommandExecutor {
    /**
     * Execute a command immediately with full lifecycle.
     * Blocks until command completes. Use for mid-command delegation.
     *
     * Example usage:
     * ```
     * commandExecutor.execute { ConfigureAxonOps(context) }
     * ```
     *
     * @param commandFactory Lambda that creates the command instance
     * @return Exit code (0 for success, non-zero for failure)
     */
    fun <T : PicoCommand> execute(commandFactory: () -> T): Int

    /**
     * Schedule a command to run after the current command's lifecycle completes.
     * The scheduled command runs with its own full lifecycle.
     *
     * Example usage:
     * ```
     * commandExecutor.schedule { Up(context) }
     * ```
     *
     * @param commandFactory Lambda that creates the command instance
     */
    fun <T : PicoCommand> schedule(commandFactory: () -> T)
}

/**
 * Dependencies for requirement checking during command execution.
 *
 * @property profileStore the profile store: whether the profile is set up, and its SSH key
 * @property dockerClientProvider Provides Docker client for availability checks
 * @property workspaceTarget refuses a command whose workspace belongs to another profile
 * @property savedProfiles the saved profiles, named when the active profile is not set up
 * @property binding binds the workspace to the active profile before a [BindsWorkspace] command runs
 */
data class RequirementCheckDeps(
    val profileStore: ProfileStore,
    val dockerClientProvider: DockerClientProvider,
    val workspaceTarget: WorkspaceTargetCheck,
    val savedProfiles: SavedProfiles,
    val binding: WorkspaceBinding,
)

/**
 * Default implementation of CommandExecutor.
 *
 * Uses a thread-local queue to support nested command chains - each thread
 * maintains its own queue of scheduled commands.
 */
class DefaultCommandExecutor(
    private val context: Context,
    private val clusterStateManager: ClusterStateManager,
    private val requirementCheckDeps: RequirementCheckDeps,
    private val resourceManager: ResourceManager,
    private val eventBus: EventBus,
    private val proxyPreflight: ProxyPreflight,
    private val proxyAvailability: ProxyAvailability,
    private val profileSetupProvider: ProfileSetupCommandProvider,
) : CommandExecutor,
    KoinComponent {
    // Lazy injection - only resolves when first accessed (defers AWS dependency chain)
    private val backupRestoreService: BackupRestoreService by inject()

    // The process environment Koin binds, so a test's result does not depend on the shell that ran it.
    private val environment: ProcessEnvironment by inject()

    // Lazy for the same reason: the handlers take no profile, but resolving them stays off the startup path.
    private val failureReporter: CommandFailureReporter by inject()

    // Built when a command first needs a profile, from the registry Koin binds.
    private val pluginModules: PluginModuleLoader by lazy {
        PluginModuleLoader(get(), requirementCheckDeps.profileStore, clusterStateManager, eventBus)
    }

    // Thread-local queue for deferred command factories (supports nested command chains)
    private val scheduledQueue = ThreadLocal.withInitial { ArrayDeque<() -> PicoCommand>() }

    override fun <T : PicoCommand> execute(commandFactory: () -> T): Int {
        val command = commandFactory()
        return executeWithLifecycle(command)
    }

    override fun <T : PicoCommand> schedule(commandFactory: () -> T) {
        scheduledQueue.get().addLast(commandFactory)
    }

    /**
     * Execute a command with full lifecycle, then process any scheduled commands.
     * This is the entry point for top-level command execution (called by CommandLineParser).
     *
     * The SOCKS5 proxy is started by [checkRequirements] — see [ensureProxyRunning] — only for
     * the command(s) actually executed (this one, and any it schedules or delegates to) that
     * carry [RequiresProxy]. A command that never declares the dependency never starts a tunnel.
     *
     * @param command The command to execute
     * @return Exit code (0 for success, non-zero for failure)
     */
    fun executeTopLevel(command: PicoCommand): Int =
        // Failures raised outside executeWithLifecycle (state restore, resource cleanup) would
        // otherwise reach Picocli as a raw stack trace. An Error (out of memory) is not ours to report.
        runCatchingException { runTopLevel(command) }.getOrElse(::reportFailure)

    private fun runTopLevel(command: PicoCommand): Int {
        // VPC reconstruction from environment variable (if set). A restore reads and writes the
        // target, which a target-less command never does.
        if (command::class.annotations.none { it is TargetLess }) {
            handleVpcReconstructionFromEnv()
        }

        // Pessimistic until the commands return: a throw out of them leaves it non-zero.
        var exitCode = Constants.ExitCodes.ERROR
        try {
            exitCode = runCommands(command)
            return exitCode
        } finally {
            // The one place the scheduled queue is emptied. A failure (runCommands returns at the
            // first one) or a throw (Ctrl-C in the REPL) can leave commands queued on this thread,
            // and they depend on the commands before them having worked. The REPL runs its next
            // line on the same thread, which would run them unasked.
            scheduledQueue.get().clear()
            closeResources(commandSucceeded = exitCode == 0)
        }
    }

    /**
     * Runs [command] and then each command it scheduled, stopping at the first failure. A failed
     * [command] runs none of them.
     */
    private fun runCommands(command: PicoCommand): Int {
        val exitCode = executeWithLifecycle(command)
        if (exitCode != 0) return exitCode
        while (scheduledQueue.get().isNotEmpty()) {
            val scheduledCommand = scheduledQueue.get().removeFirst()()
            val scheduledExitCode = executeWithLifecycle(scheduledCommand)
            if (scheduledExitCode != 0) return scheduledExitCode
        }
        return exitCode
    }

    /**
     * Closes the command's resources in non-interactive mode (CLI commands); in interactive mode
     * (REPL/Server) they stay open for reuse.
     *
     * A failure to close is reported only when the commands succeeded, and then it fails the run.
     * After a failure the user already saw its one report, so a close failure is only logged: a
     * second report would bury the first. A JVM [Error] still propagates either way.
     */
    private fun closeResources(commandSucceeded: Boolean) {
        if (context.isInteractive) return
        log.debug { "Non-interactive mode: cleaning up resources" }
        runCatchingException { resourceManager.closeAll() }.onFailure { e ->
            if (commandSucceeded) throw e
            log.warn(e) { "Closing resources failed after a failed command; the command's failure was reported" }
        }
    }

    /**
     * Starts the SOCKS5 proxy for commands that carry [RequiresProxy] (see [checkRequirements]),
     * when the cluster is provisioned, infrastructure is UP, and its network mode is `socks`, and
     * records the cluster's network mode for the shell-side tool wrappers (see [ProxyPreflight]).
     *
     * A failure to establish the proxy propagates to the caller rather than being swallowed:
     * the annotation is the assertion that the command cannot proceed without a working tunnel,
     * so publishing a dead one (or silently running without it) would only defer the failure to
     * a more confusing Fabric8/HTTP error later. `Down` is never annotated, so it never starts a
     * tunnel it would immediately have to tear down.
     */
    private fun ensureProxyRunning() = proxyPreflight.ensureTunnel()

    /**
     * Executes a command with the complete lifecycle:
     * 1. Check requirements (may propagate a failure, exit the process, or run setup)
     * 2. Execute command (includes @PreExecute, execute(), @PostExecute via PicoCommand.call())
     * 3. Handle post-success actions
     *
     * Requirement checks and command execution share one try/catch so that a failure raised
     * while checking requirements (e.g. [RequiresProxy] failing to establish the tunnel) is
     * reported and converted to a non-zero exit code exactly like a failure inside the command
     * itself, rather than escaping uncaught.
     */
    private fun executeWithLifecycle(command: PicoCommand): Int {
        val exitCode =
            runCatchingException {
                checkRequirements(command) ?: command.call()
            }.getOrElse(::reportFailure)

        // 3. Post-success actions
        if (exitCode == 0) {
            handlePostSuccessActions(command)
        }

        return exitCode
    }

    /**
     * Reports [failure] of a command, or of its requirement checks, through [CommandFailureReporter]
     * and returns the exit code that stands for it. An [InterruptedException] is Ctrl-C or SIGTERM in
     * REPL or server mode: cancellation is not a command failure, so it propagates;
     * [runCatchingException] has already restored the interrupt flag.
     */
    private fun reportFailure(failure: Throwable): Int {
        if (failure is InterruptedException) throw failure
        failureReporter.report(failure)
        return Constants.ExitCodes.ERROR
    }

    /**
     * Checks and enforces command requirements based on annotations.
     * May exit the process if requirements cannot be satisfied.
     *
     * @return null when the command may run, or the non-zero exit code of a profile setup that ran
     *   for it and failed: the setup reported its failure, so the command does not run and nothing
     *   says to run it again
     */
    private fun checkRequirements(command: PicoCommand): Int? {
        val annotations = command::class.annotations

        // Clear any proxy failure or tunnel recorded for a previous command before this one runs. Without
        // this, a Server/Repl session that keeps the process alive across many commands could
        // let a stale failure from an earlier command leak into a later one that never touched
        // the proxy at all.
        proxyAvailability.clear()
        proxyPreflight.clear()

        // A workspace from another profile or location would reach the wrong account or region. The check
        // runs before profile setup, so a setup never starts for a profile the workspace refuses: an
        // unreadable default-profile, a state.local.json that names another profile or cannot be read.
        // Before setup it compares no location.
        if (annotations.none { it is TargetLess }) {
            requirementCheckDeps.workspaceTarget.verify()
        }

        // `init` binds an unbound directory here, after the parse and before the setup gate, whose
        // exit after a setup must not lose the binding.
        if (annotations.any { it is BindsWorkspace }) {
            val active = context.activeProfile
            requirementCheckDeps.binding.bind(active.name, active.source)
        }

        // Check if the command requires profile setup
        if (annotations.any { it is RequireProfileSetup } && !requirementCheckDeps.profileStore.isSetup()) {
            announceProfileNotSetUp()
            // Run setup command with full lifecycle; a setup that failed has reported why.
            val setupExitCode = executeWithLifecycle(profileSetupProvider.create())
            if (setupExitCode != 0) return setupExitCode

            // Show message and exit
            eventBus.emit(Event.Command.RetryInstruction)
            exitProcess(0)
        }

        // The active target's command module (a managed target's lifecycle ports), loaded once the profile
        // is known to be set up. A command that needs no profile loads nothing.
        if (annotations.any { it is RequireProfileSetup }) {
            pluginModules.load(getKoin(), readsTarget = annotations.none { it is TargetLess })
        }

        // Check if the command requires Docker
        if (annotations.any { it is RequireDocker }) {
            if (!checkDockerAvailability()) {
                eventBus.emit(Event.Command.DockerNotAvailable)
                eventBus.emit(
                    Event.Command.DockerSetupInstruction(
                        "Please ensure Docker is installed and running before executing this command.",
                    ),
                )
                exitProcess(1)
            }
        }

        // Check if the command requires an SSH key
        if (annotations.any { it is RequireSSHKey }) {
            if (!checkSSHKeyAvailability()) {
                eventBus.emit(Event.Command.SshKeyMissing(requirementCheckDeps.profileStore.sshKeyPath))
                exitProcess(1)
            }
        }

        // Start the SOCKS5 proxy for commands that declare a dependency on it. A failure here
        // propagates — see ensureProxyRunning — and is caught by the try/catch in
        // executeWithLifecycle exactly like a failure inside the command itself.
        //
        // The single exception is a command whose annotation sets tolerateFailure = true
        // (currently only Status, see RequiresProxy's KDoc and design decision D9). For that
        // narrow, explicitly-declared case, the failure is recorded on ProxyAvailability instead
        // of propagating, and the command runs anyway — it is the command's own job to query
        // ProxyAvailability and degrade. This is not the blanket "proceeding without proxy"
        // swallow this change removed: it applies only to a command that opted in at its
        // declaration site, and only to this one failure.
        val requiresProxy = annotations.filterIsInstance<RequiresProxy>().firstOrNull()
        if (requiresProxy != null) {
            if (requiresProxy.tolerateFailure) {
                runCatching { ensureProxyRunning() }
                    .onFailure { e ->
                        log.warn(e) {
                            "Proxy failed to establish for ${command::class.simpleName}; " +
                                "this command tolerates the failure and will report degraded state"
                        }
                        proxyAvailability.recordFailure(e)
                    }
            } else {
                ensureProxyRunning()
            }
        }
        return null
    }

    /**
     * Says which profile is not set up and where its name came from, before setup starts for it, so
     * a misspelt `EASY_DB_LAB_PROFILE` or a file that names a deleted profile is seen. A first run,
     * with the built-in profile and nothing saved, needs no such line.
     */
    private fun announceProfileNotSetUp() {
        val active = context.activeProfile
        val saved = requirementCheckDeps.savedProfiles.names()
        if (active.source == ProfileSource.BUILT_IN && saved.isEmpty()) return
        eventBus.emit(Event.Setup.ProfileNotSetUp(active.name, active.source, saved))
    }

    /**
     * Handles post-success actions based on command annotations.
     */
    private fun handlePostSuccessActions(command: PicoCommand) {
        if (command::class.annotations.any { it is TriggerBackup }) {
            performIncrementalBackup()
        }
    }

    /**
     * Performs incremental backup of configuration files to S3.
     *
     * Computes hashes of all backup targets and uploads only files that have changed
     * since the last backup.
     */
    private fun performIncrementalBackup() {
        // Skip if no state file exists
        if (!clusterStateManager.exists()) {
            log.debug { "Skipping backup: no state file exists" }
            return
        }

        val state = clusterStateManager.load()

        // Skip if no S3 bucket configured
        if (state.s3Bucket.isNullOrBlank()) {
            log.debug { "Skipping backup: no S3 bucket configured" }
            return
        }

        backupRestoreService
            .backupChanged(context.workingDirectory.absolutePath, state)
            .onSuccess { result ->
                if (result.filesUploaded > 0) {
                    // Update state with new hashes
                    clusterStateManager.update { it.backupHashes = it.backupHashes + result.updatedHashes }
                    eventBus.emit(Event.Backup.IncrementalBackupComplete(result.filesUploaded))
                }
            }.onFailure { e ->
                log.warn(e) { "Incremental backup failed" }
                eventBus.emit(Event.Backup.IncrementalBackupFailed(e.message ?: "Unknown error"))
            }
    }

    private fun checkDockerAvailability(): Boolean =
        runCatchingException {
            val dockerClient = requirementCheckDeps.dockerClientProvider.getDockerClient()
            // Try to list images as a simple health check
            dockerClient.listImages("", "")
        }.onFailure { e -> log.error(e) { "Docker availability check failed" } }.isSuccess

    private fun checkSSHKeyAvailability(): Boolean = File(requirementCheckDeps.profileStore.sshKeyPath).exists()

    /**
     * Handles VPC state reconstruction from environment variable.
     *
     * If EASY_DB_LAB_RESTORE_VPC is set, reconstructs state from the specified VPC ID
     * before a command that is not target-less. This allows recovery of state from an existing
     * AWS environment without needing command-line flags.
     */
    private fun handleVpcReconstructionFromEnv() {
        val vpcId = environment["EASY_DB_LAB_RESTORE_VPC"] ?: return

        backupRestoreService
            .restoreFromVpc(vpcId)
            .onFailure { error ->
                log.error(error) { "Failed to restore from VPC: $vpcId" }
                throw error
            }
    }

    companion object {
        private val log = KotlinLogging.logger {}
    }
}
