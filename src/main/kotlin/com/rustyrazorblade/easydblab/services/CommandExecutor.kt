package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.services.command.CommandGates
import com.rustyrazorblade.easydblab.services.command.GateCall
import com.rustyrazorblade.easydblab.services.command.PostSuccessHooks
import com.rustyrazorblade.easydblab.services.command.isTargetLess
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.ArrayDeque

/**
 * Service for executing commands with full lifecycle support.
 *
 * Provides two scheduling modes:
 * - [execute]: Execute a command immediately with full lifecycle. Use for mid-command delegation.
 * - [schedule]: Schedule a command to run after the current command's lifecycle completes.
 *
 * The full lifecycle includes:
 * 1. The command gates, in order (see [CommandGates]: workspace target, binding, profile setup,
 *    target module, Docker, SSH key, tunnel)
 * 2. Pre-execute hooks (@PreExecute)
 * 3. Command execution
 * 4. Post-execute hooks (@PostExecute)
 * 5. The post-success hooks (see [PostSuccessHooks]: the incremental backup for @TriggerBackup)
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
 * Default implementation of CommandExecutor: the dispatch queue and the top-level run. What runs
 * before and after a command is not here: the [gates] and [hooks] choose it by the command's
 * annotations.
 *
 * Uses a thread-local queue to support nested command chains - each thread
 * maintains its own queue of scheduled commands.
 *
 * @param proxyPreflight holds the tunnel outcome of the command that runs; cleared before every command
 * @param vpcRestore the restore from `EASY_DB_LAB_RESTORE_VPC`, run before a top-level command
 * @param failureReporter lazy, so the provider error handlers stay off the startup path
 */
class DefaultCommandExecutor(
    private val context: Context,
    private val resourceManager: ResourceManager,
    private val gates: CommandGates,
    private val hooks: PostSuccessHooks,
    private val proxyPreflight: ProxyPreflight,
    private val vpcRestore: EnvVpcRestore,
    private val failureReporter: Lazy<CommandFailureReporter>,
) : CommandExecutor {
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
     * The SOCKS5 proxy is started by a gate (`ProxyGate`) only for the command(s) actually executed
     * (this one, and any it schedules or delegates to) that carry `@RequiresProxy`. A command that
     * never declares the dependency never starts a tunnel.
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
        if (!command::class.annotations.isTargetLess()) {
            vpcRestore.restoreIfRequested()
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
     * Executes a command with the complete lifecycle:
     * 1. Clear the previous command's tunnel outcome, then run the gates in order; the first that
     *    returns an exit code ends the lifecycle with it (a gate may also exit the process, or run
     *    profile setup through this same lifecycle)
     * 2. Execute command (includes @PreExecute, execute(), @PostExecute via PicoCommand.call())
     * 3. Run the post-success hooks that apply, when the exit code is 0
     *
     * The gates and the command share one try/catch so that a failure raised by a gate (e.g.
     * `@RequiresProxy` failing to establish the tunnel) is reported and converted to a non-zero exit
     * code exactly like a failure inside the command itself, rather than escaping uncaught.
     */
    private fun executeWithLifecycle(command: PicoCommand): Int {
        val annotations = command::class.annotations
        val exitCode =
            runCatchingException {
                // Clear any tunnel or proxy failure recorded for a previous command, before any gate.
                // Without this, a Server/Repl session that keeps the process alive across many
                // commands could let a stale failure from an earlier command leak into a later one
                // that never touched the proxy at all, or one an earlier gate refused.
                proxyPreflight.clear()
                val call = GateCall(command, annotations, ::executeWithLifecycle)
                gates.inOrder.firstNotNullOfOrNull { gate -> if (gate.applies(annotations)) gate.check(call) else null }
                    ?: command.call()
            }.getOrElse(::reportFailure)

        if (exitCode == 0) {
            // A hook failure (the backup cannot read state.json) propagates, as it did before the
            // split: executeTopLevel reports it once and exits 1, which fails the command.
            hooks.inOrder.filter { it.applies(annotations) }.forEach { it.run(command) }
        }

        return exitCode
    }

    /**
     * Reports [failure] of a command, or of its gates, through [CommandFailureReporter]
     * and returns the exit code that stands for it. An [InterruptedException] is Ctrl-C or SIGTERM in
     * REPL or server mode: cancellation is not a command failure, so it propagates;
     * [runCatchingException] has already restored the interrupt flag.
     */
    private fun reportFailure(failure: Throwable): Int {
        if (failure is InterruptedException) throw failure
        failureReporter.value.report(failure)
        return Constants.ExitCodes.ERROR
    }

    companion object {
        private val log = KotlinLogging.logger {}
    }
}
