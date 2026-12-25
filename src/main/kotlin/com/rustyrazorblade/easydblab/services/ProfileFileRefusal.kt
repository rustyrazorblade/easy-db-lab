package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.ProfileSourceProblem
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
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

/**
 * The profile a workspace that holds a `state.json` was set up with, from [localState]. Such a
 * workspace is bound to that profile for good, so a missing file fails with
 * [Event.Setup.WorkspaceProfileMissing] and one that cannot be read with
 * [Event.Setup.ProfileFileUnreadable]; both name the file and say to restore it with that profile.
 *
 * [WorkspaceTargetCheck] and a forced VPC restore read the bound profile through this one function.
 *
 * @throws CommandFailedException after it emits the refusal
 */
fun EventBus.requireBoundProfile(localState: WorkspaceLocalStateFile): String =
    when (val read = localState.read()) {
        is StoredProfileName.Found -> read.name
        StoredProfileName.Absent -> {
            val missing = Event.Setup.WorkspaceProfileMissing(localState.displayFile.absolutePath)
            emit(missing)
            throw CommandFailedException(missing.toDisplayString())
        }
        is StoredProfileName.Unreadable ->
            refuseUnreadableProfileFile(ProfileSourceProblem(ProfileSource.WORKSPACE, read.file, read.reason))
    }
