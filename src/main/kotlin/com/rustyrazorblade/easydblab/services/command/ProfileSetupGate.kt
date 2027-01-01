package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedProfiles
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider

/**
 * Runs profile setup for a [RequireProfileSetup] command whose profile is not set up, then ends the
 * process with the line that says to run the command again. A setup that fails has reported why:
 * the command ends with the setup's exit code, does not run, and nothing says to retry.
 */
class ProfileSetupGate(
    private val context: Context,
    private val profileStore: ProfileStore,
    private val savedProfiles: SavedProfiles,
    private val setupProvider: ProfileSetupCommandProvider,
    private val eventBus: EventBus,
    private val processExit: ProcessExit,
) : CommandGate {
    override fun applies(annotations: List<Annotation>): Boolean = annotations.any { it is RequireProfileSetup }

    override fun check(call: GateCall): Int? {
        if (profileStore.isSetup()) return null
        announceProfileNotSetUp()
        // Run setup command with full lifecycle; a setup that failed has reported why.
        val setupExitCode = call.runThroughLifecycle(setupProvider.create())
        if (setupExitCode != 0) return setupExitCode

        // Show message and exit
        eventBus.emit(Event.Command.RetryInstruction)
        processExit.exit(0)
    }

    /**
     * Says which profile is not set up and where its name came from, before setup starts for it, so
     * a misspelt `EASY_DB_LAB_PROFILE` or a file that names a deleted profile is seen. A first run,
     * with the built-in profile and nothing saved, needs no such line.
     */
    private fun announceProfileNotSetUp() {
        val active = context.activeProfile
        val saved = savedProfiles.names()
        if (active.source == ProfileSource.BUILT_IN && saved.isEmpty()) return
        eventBus.emit(Event.Setup.ProfileNotSetUp(active.name, active.source, saved))
    }
}
