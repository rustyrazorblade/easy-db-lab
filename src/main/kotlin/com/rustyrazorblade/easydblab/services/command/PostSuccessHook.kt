package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.kernel.PicoCommand

/**
 * One step the command executor runs after a command exits 0, chosen by the command's annotations.
 * A hook never runs after a failed command.
 */
interface PostSuccessHook {
    /** Whether this hook runs for a command with [annotations]. */
    fun applies(annotations: List<Annotation>): Boolean

    /** Runs the step for [command], which has just succeeded. A throw propagates to the caller. */
    fun run(command: PicoCommand)
}

/** The hooks, in the order they run; a named wrapper for the same reason as [CommandGates]. */
class PostSuccessHooks(
    val inOrder: List<PostSuccessHook>,
)
