package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileException
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.activeLocation
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import kotlinx.serialization.SerializationException

/**
 * Refuses a command whose workspace belongs to another profile or another location.
 *
 * A workspace is bound to the profile its `state.local.json` names ([WorkspaceBinding]), and `init`
 * records the active profile's destination as the workspace's [Target] in `state.json`. A command run
 * with another profile, or with a profile whose destination has moved, would reach the wrong account
 * or region, so it fails before it starts.
 *
 * Every file fact is read at the time of the check, never at the start of the process, so a file a
 * VPC restore, `clean`, `init` or `profile use` wrote earlier in the same process (or REPL) is seen:
 * 1. A `default-profile` that cannot be read and decided the active profile fails first, naming the
 *    file and `profile use --global`, because the profile is not known ([refuseUnreadableAccountDefault]).
 * 2. In every directory, a binding to another profile, or one that cannot be read, fails; so does a
 *    `state.json` with no binding ([WorkspaceBinding.requireBoundTo]).
 * 3. A workspace with no `state.json` then passes.
 * 4. The location: a state that records no target, does not decode or has a blank region, and a
 *    set-up profile that cannot be read or has a blank region, fail with their remedy, so a command
 *    that passes has a region on both sides. A location that differs fails with
 *    [Event.Command.WorkspaceTargetMismatch]. Before profile setup the location is not compared.
 *
 * The executor runs the check before profile setup, so steps 1 and 2 refuse a command before a setup
 * could start for a profile the workspace does not use.
 *
 * The rules are in the cluster-lifecycle spec.
 *
 * @param profileAccess the bound profile reader, the same one `init` and the VPC restore read the
 *   active location from
 * @param activeProfile the active profile, resolved at start
 */
class WorkspaceTargetCheck(
    private val clusterStateManager: ClusterStateManager,
    private val profileStore: ProfileStore,
    private val profileAccess: ProfileAccess,
    private val eventBus: EventBus,
    private val profileFiles: ProfileFileCheck,
    private val binding: WorkspaceBinding,
    private val activeProfile: () -> ActiveProfile,
) {
    /**
     * @throws CommandFailedException when a profile file that matters cannot be read, or the
     *   workspace's profile or target is not the active profile's
     * @throws IllegalStateException when the workspace's state records no target, does not decode or
     *   records a blank region, or the active profile's file cannot be read or its region is blank
     */
    fun verify() {
        val active = activeProfile()
        eventBus.refuseUnreadableAccountDefault(profileFiles, active)
        if (!binding.requireBoundTo(active.name, active.source).holdsCluster) return
        val target =
            checkNotNull(loadState().target) {
                "This workspace's $CLUSTER_STATE records no target, so no command can tell which profile and location " +
                    "its cluster belongs to.\n$REMEDY"
            }
        // Every region read after the check (the kit store's signing region among them) may then rely on one.
        check(target.location.region?.isBlank() != true) {
            "This workspace's $CLUSTER_STATE records a location with no region, so no command can tell where its " +
                "cluster runs.\n$REMEDY"
        }
        // A command that never reads the profile runs before setup; the setup check stops one that does.
        if (!profileStore.isSetup()) return
        val location = activeLocation(active.name)
        check(location.region?.isBlank() != true) {
            "The active profile '${active.name}' records no region, so no command can tell where its clusters run.\n" +
                "Run 'profile setup' to set it."
        }
        if (target.location != location) fail(target, active, location.displayName)
    }

    /**
     * The active profile's location. A profile file that cannot be read fails here, naming the file,
     * its reason and its remedy: the location cannot be compared, so the command must not start.
     */
    private fun activeLocation(profile: String): Location =
        try {
            profileAccess.activeLocation()
        } catch (e: ProfileFileException) {
            throw IllegalStateException(
                "The active profile '$profile' cannot be read, so no command can tell whether this workspace's " +
                    "cluster is at its location.\n  ${e.file.absolutePath}\n  ${e.reason}\n${e.remedy.hint}",
                e,
            )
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
        active: ActiveProfile,
        activeLocation: String,
    ): Nothing {
        val mismatch =
            Event.Command.WorkspaceTargetMismatch(
                workspaceLocation = target.location.displayName,
                activeProfile = active.name,
                activeSource = active.source,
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
