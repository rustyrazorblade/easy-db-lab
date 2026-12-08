package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.kernel.CommandFailedException

/**
 * Refuses a command whose workspace belongs to another profile or another location.
 *
 * `init` records the active profile and its destination's location as the workspace's [Target]. A
 * later command that runs with a different active profile, or with a profile whose destination has
 * moved, would reach the wrong account or region, so it fails before it starts and names both sides.
 * A workspace with no `state.json` has no target and passes; a `state.json` whose target type no
 * target registers fails here with the load's message, which names the type.
 *
 * @param activeProfile the name of the active profile
 */
class WorkspaceTargetCheck(
    private val clusterStateManager: ClusterStateManager,
    private val profileStore: ProfileStore,
    private val activeProfile: () -> String,
) {
    /** @throws CommandFailedException when the workspace's target is not the active profile's */
    fun check() {
        if (!clusterStateManager.exists()) return
        val target = clusterStateManager.load().target ?: return
        val profile = activeProfile()
        val location = profileStore.load().destination.location
        if (target.profile != profile || target.location != location) {
            throw CommandFailedException(
                "This workspace's cluster was created with profile '${target.profile}' at ${target.location}, " +
                    "but the active profile is '$profile' at $location. " +
                    "Set EASY_DB_LAB_PROFILE=${target.profile}, or run the command in that profile's workspace.",
            )
        }
    }
}
