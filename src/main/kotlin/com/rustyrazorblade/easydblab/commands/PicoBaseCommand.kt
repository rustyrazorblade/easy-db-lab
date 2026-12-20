package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.TimeParseException
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventContext
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.services.CommandExecutor
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import picocli.CommandLine.Command

/**
 * Base class for PicoCLI commands that need remote operations.
 *
 * Provides injected services for SSH operations, cluster state, and event bus.
 * Most commands extend this class to get access to common infrastructure services.
 *
 * All dependencies are injected via Koin, including Context. Commands are instantiated
 * by KoinCommandFactory which ensures proper dependency injection.
 *
 * Automatically pushes/pops [EventContext] around command execution so that events
 * emitted during a command carry the correct command name. When commands call other
 * commands (e.g., Init calls Up), the stack ensures the innermost command name is reported.
 */
abstract class PicoBaseCommand :
    PicoCommand,
    KoinComponent {
    /** Injected Context for accessing configuration and state directories. */
    protected val context: Context by inject()

    /** Injected RemoteOperationsService for SSH operations. */
    protected val remoteOps: RemoteOperationsService by inject()

    /** Injected EventBus for emitting structured domain events. */
    protected val eventBus: EventBus by inject()

    /** Injected ClusterStateManager for cluster state management. */
    protected val clusterStateManager: ClusterStateManager by inject()

    /** Convenience property to get the current ClusterState. */
    protected val clusterState by lazy { clusterStateManager.load() }

    /**
     * Refuses to run a command that depends on the local observability stack when the cluster is in
     * telemetry-redirect mode. A redirect cluster has no local Mimir, Loki, Tempo,
     * Pyroscope, or Grafana — that data lives on the external stack — so a command that reads or
     * reconfigures those backends has nothing here to act on. It refuses cleanly rather than failing
     * later with an opaque connection error.
     *
     * @param commandName the user-facing command name, used in the message (e.g. "metrics ls").
     */
    protected fun requireLocalTelemetryStack(commandName: String) {
        if (clusterState.initConfig?.telemetryRedirect != null) {
            eventBus.emit(Event.Provision.RedirectCommandUnavailable(commandName))
            error("$commandName is unavailable on a telemetry-redirect cluster.")
        }
    }

    /**
     * Prints [message] and fails the command with it. The failure reporter prints nothing for a
     * [CommandFailedException], because it assumes the command already told the user; this is the
     * one call that keeps that promise, so a failure is never silent.
     */
    protected fun failWith(
        message: String,
        cause: Throwable? = null,
    ): Nothing {
        println(message)
        throw CommandFailedException(message, cause)
    }

    /**
     * Runs [read], which reads a time, a duration or a window the user typed, and fails the command
     * with the parser's message, after [prefix], when it cannot be read. The message is printed once,
     * not as a stack of exception class names.
     */
    protected fun <T> readingTime(
        prefix: String = "",
        read: () -> T,
    ): T =
        try {
            read()
        } catch (e: TimeParseException) {
            failWith(prefix + (e.message ?: "Cannot read the time."), e)
        }

    /**
     * Runs [nested] through [executor] with its full lifecycle, and fails this command when it
     * exits non-zero. The executor has already printed the nested command's own error, so the
     * failure emits only [Event.Command.NestedCommandFailed], naming both commands, and throws
     * [CommandFailedException].
     */
    protected fun runNested(
        executor: CommandExecutor,
        nested: PicoCommand,
    ) {
        val exitCode = executor.execute { nested }
        if (exitCode != 0) {
            val nestedName = commandName(nested) ?: nested::class.java.simpleName
            val ownName = commandName(this) ?: this::class.java.simpleName
            eventBus.emit(Event.Command.NestedCommandFailed(command = ownName, nested = nestedName, exitCode = exitCode))
            throw CommandFailedException("$ownName failed: $nestedName exited with code $exitCode")
        }
    }

    private fun commandName(command: PicoCommand): String? = command::class.java.getAnnotation(Command::class.java)?.name

    /**
     * Wraps the PicoCommand lifecycle with EventContext push/pop.
     * The command name is derived from the @Command annotation.
     */
    override fun call(): Int {
        val commandName = this::class.java.getAnnotation(Command::class.java)?.name
        if (commandName != null) {
            EventContext.push(commandName)
        }
        try {
            return super.call()
        } finally {
            if (commandName != null) {
                EventContext.pop()
            }
        }
    }
}
