package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ProfileSourceProblem
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException

/**
 * Fails a command over a profile file that cannot be read: emits [Event.Setup.ProfileFileUnreadable]
 * for [problem] and throws [CommandFailedException] with the same text.
 *
 * `profile setup` and [WorkspaceTargetCheck] both refuse this way, so the event and the message a
 * user sees are built in one place.
 */
fun EventBus.refuseUnreadableProfileFile(problem: ProfileSourceProblem): Nothing {
    val event = Event.Setup.ProfileFileUnreadable(problem.source, problem.file.absolutePath, problem.reason)
    emit(event)
    throw CommandFailedException(event.toDisplayString())
}
