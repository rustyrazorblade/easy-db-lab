package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.RequireSSHKey
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import java.io.File

/** Ends the process with exit code 1 before a [RequireSSHKey] command when the profile's SSH key file is missing. */
class SshKeyGate(
    private val profileStore: ProfileStore,
    private val eventBus: EventBus,
    private val processExit: ProcessExit,
) : CommandGate {
    override fun applies(annotations: List<Annotation>): Boolean = annotations.any { it is RequireSSHKey }

    override fun check(call: GateCall): Int? {
        if (!File(profileStore.sshKeyPath).exists()) {
            eventBus.emit(Event.Command.SshKeyMissing(profileStore.sshKeyPath))
            processExit.exit(Constants.ExitCodes.ERROR)
        }
        return null
    }
}
