package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException

/**
 * Refuses a command whose workspace belongs to another profile or another location.
 *
 * `init` records the active profile and its destination's location as the workspace's [Target]. A
 * later command that runs with a different active profile, or with a profile whose destination has
 * moved, would reach the wrong account or region, so it fails before it starts: it emits
 * [Event.Command.WorkspaceTargetMismatch], which names both sides, and throws
 * [CommandFailedException]. A workspace with no `state.json` has no target and passes; a
 * `state.json` whose target type no target registers fails here with the load's message, which
 * names the type. The location is compared only once the profile is set up, so a command that never
 * reads the profile, such as `kit list`, still runs without one.
 *
 * @param activeProfile the name of the active profile
 */
class WorkspaceTargetCheck(
    private val clusterStateManager: ClusterStateManager,
    private val profileStore: ProfileStore,
    private val eventBus: EventBus,
    private val activeProfile: () -> String,
) {
    /** @throws CommandFailedException when the workspace's target is not the active profile's */
    fun check() {
        if (!clusterStateManager.exists()) return
        val target = clusterStateManager.load().target ?: return
        val profile = activeProfile()
        if (target.profile != profile) fail(target, profile, activeLocation = null)
        // A command that never reads the profile runs before setup; the setup check stops one that does.
        if (!profileStore.isSetup()) return
        val location = profileStore.load().destination.location
        if (target.location != location) fail(target, profile, location.displayName)
    }

    private fun fail(
        target: Target,
        profile: String,
        activeLocation: String?,
    ): Nothing {
        val mismatch =
            Event.Command.WorkspaceTargetMismatch(
                workspaceProfile = target.profile,
                workspaceLocation = target.location.displayName,
                activeProfile = profile,
                activeLocation = activeLocation,
            )
        eventBus.emit(mismatch)
        throw CommandFailedException(mismatch.toDisplayString())
    }
}
