package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.ProfileSourceProblem
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException

/**
 * Fails a command over a profile file that cannot be read: emits [Event.Setup.ProfileFileUnreadable]
 * for [problem] and throws [CommandFailedException] with the same text.
 *
 * `profile setup`, [WorkspaceBinding] and [refuseUnreadableAccountDefault] all refuse this way, so
 * the event and the message a user sees are built in one place.
 */
fun EventBus.refuseUnreadableProfileFile(problem: ProfileSourceProblem): Nothing {
    val event =
        Event.Setup.ProfileFileUnreadable(
            problem.source,
            problem.file.absolutePath,
            problem.reason,
            problem.holdsCluster,
            problem.saved,
        )
    emit(event)
    throw CommandFailedException(event.toDisplayString())
}

/**
 * Fails when the account's `default-profile` decided the [active] profile and cannot be read, in
 * any directory. The profile is then not known, so nothing may run or bind as the built-in profile
 * that such a file left active. [WorkspaceTargetCheck] and the VPC restore both call it.
 *
 * @throws CommandFailedException after it emits [Event.Setup.ProfileFileUnreadable]
 */
fun EventBus.refuseUnreadableAccountDefault(
    profileFiles: ProfileFileCheck,
    active: ActiveProfile,
) {
    profileFiles.problem(active)?.let(::refuseUnreadableProfileFile)
}
