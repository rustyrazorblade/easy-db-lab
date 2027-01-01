package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.kernel.PicoCommand

/**
 * One check the command executor runs before a command, chosen by the command's annotations.
 *
 * Gates run in the order of [CommandGates]. The first gate that returns an exit code stops the
 * later gates and the command. A new command annotation is a new gate class and one entry in that
 * list; the executor does not change.
 */
interface CommandGate {
    /** Whether this gate runs for a command with [annotations]. */
    fun applies(annotations: List<Annotation>): Boolean

    /**
     * Runs the check.
     *
     * @return null when the command may go on, or the exit code the command ends with when it
     *   must not run. A throw is reported as a failure of the command.
     */
    fun check(call: GateCall): Int?
}

/**
 * The command a gate checks, its annotations, and a way to run another command through the full
 * lifecycle, as profile setup does. The executor builds one per command.
 *
 * The nested runner is a call parameter, not a dependency: a gate that held the executor would make
 * a construction cycle in Koin.
 */
class GateCall(
    val command: PicoCommand,
    val annotations: List<Annotation>,
    private val lifecycle: (PicoCommand) -> Int,
) {
    /** Runs [other] with the full lifecycle (gates, the command, the hooks) and returns its exit code. */
    fun runThroughLifecycle(other: PicoCommand): Int = lifecycle(other)
}

/**
 * The gates, in the order they run. A named wrapper, because Koin keys a definition by its erased
 * class, so a bare `List` binding would collide with any other list.
 */
class CommandGates(
    val inOrder: List<CommandGate>,
)

/** Whether a command with these annotations is [TargetLess]: it never reads or writes the target. */
internal fun List<Annotation>.isTargetLess(): Boolean = any { it is TargetLess }
