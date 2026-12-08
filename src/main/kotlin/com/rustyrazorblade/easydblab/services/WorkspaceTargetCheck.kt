package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import kotlinx.serialization.SerializationException

/**
 * Refuses a command whose workspace belongs to another profile or another location.
 *
 * `init` records the active profile and its destination's location as the workspace's [Target]. A
 * later command that runs with a different active profile, or with a profile whose destination has
 * moved, would reach the wrong account or region, so it fails before it starts: it emits
 * [Event.Command.WorkspaceTargetMismatch], which names both sides, and throws
 * [CommandFailedException]. A workspace with no `state.json` has no target and passes. A
 * `state.json` that records no target fails here, before the command reads it; a file written before
 * the target was recorded gets one from `LegacyTargetRead`. A `state.json` whose target type no
 * target registers fails here with the load's message, which names the type, and points to a new
 * workspace or `clean`. The location is compared only once the profile is set up, so a command
 * that never reads the profile, such as `kit list`, still runs without one.
 *
 * @param activeProfile the name of the active profile
 */
class WorkspaceTargetCheck(
    private val clusterStateManager: ClusterStateManager,
    private val profileStore: ProfileStore,
    private val eventBus: EventBus,
    private val activeProfile: () -> String,
) {
    /**
     * @throws CommandFailedException when the workspace's target is not the active profile's
     * @throws IllegalStateException when the workspace's state records no target or does not decode
     */
    fun check() {
        if (!clusterStateManager.exists()) return
        val target =
            checkNotNull(loadState().target) {
                "This workspace's $CLUSTER_STATE records no target, so no command can tell which profile and location " +
                    "its cluster belongs to.\n$REMEDY"
            }
        val profile = activeProfile()
        if (target.profile != profile) fail(target, profile, activeLocation = null)
        // A command that never reads the profile runs before setup; the setup check stops one that does.
        if (!profileStore.isSetup()) return
        val location = profileStore.load().destination.location
        if (target.location != location) fail(target, profile, location.displayName)
    }

    /** The workspace's state; one that does not decode fails with the load's reason and the way out. */
    private fun loadState(): ClusterState =
        try {
            clusterStateManager.load()
        } catch (e: SerializationException) {
            throw IllegalStateException(
                "${e.message}\n$REMEDY",
                e,
            )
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

    private companion object {
        /** The way out of a workspace whose state names no usable target: it cannot be repaired in place. */
        const val REMEDY = "Run the command in a new workspace, or remove this one with 'clean'."
    }
}
