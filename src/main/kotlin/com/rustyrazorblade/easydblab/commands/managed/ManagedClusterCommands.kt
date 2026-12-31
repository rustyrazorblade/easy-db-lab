package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.commands.Down
import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.deleteWithoutFollowingLinks
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.NetworkMode
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.activeLocation
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import com.rustyrazorblade.easydblab.services.K8sClientProvider
import com.rustyrazorblade.easydblab.services.ManagedKubeconfig
import com.rustyrazorblade.easydblab.services.TeardownPlanner
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterProvisioning
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterTeardown
import com.rustyrazorblade.easydblab.services.lifecycle.CurrentCluster
import com.rustyrazorblade.easydblab.services.lifecycle.ManagedInitRequest
import com.rustyrazorblade.easydblab.services.lifecycle.StatusSections
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownRequest
import org.koin.core.Koin
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * `init`, `up`, `down` and `status` on a destination whose cluster the provider manages, such as
 * EKS: easy-db-lab makes no VM, runs no SSH and installs no K3s there, and reaches the cluster API
 * directly with the workspace kubeconfig.
 *
 * Each of the four commands hands its work here in one line when the active target's module binds
 * [ClusterProvisioning] ([bound]); the VM path is unchanged. The target does the provider's part
 * through the lifecycle ports, and this class does what every managed target shares: the refused
 * options, the state, the kubeconfig and the output.
 *
 * @param provisioning the bound port that makes this the managed path
 */
class ManagedClusterCommands(
    private val provisioning: ClusterProvisioning,
) : KoinComponent {
    private val context: Context by inject()
    private val eventBus: EventBus by inject()
    private val clusterStateManager: ClusterStateManager by inject()
    private val profile: ProfileAccess by inject()
    private val teardown: ClusterTeardown by inject()
    private val statusSections: StatusSections by inject()
    private val kubeconfig: ManagedKubeconfig by inject()
    private val planner: TeardownPlanner by inject()
    private val nodes: K8sClientProvider by inject()

    /**
     * Records the managed cluster [init] describes: its target's init settings, the `direct`
     * network mode and the profile's location. Nothing is made until `up`.
     *
     * @throws CommandFailedException when [init] uses an option only a VM destination has, or
     *   `--clean` would delete the record of infrastructure that still exists
     */
    fun init(init: Init) {
        refuseVmOnly("init", VmOnlyOptions.INIT.givenIn(init))
        init.validateParameters()
        val settings =
            provisioning.initSettings(
                ManagedInitRequest(init.name, init.resolvedDbCount, init.resolvedDbInstanceType, init.azs, init.open, init.tags),
            )
        init.prepareWorkspace(::refuseRecordedInfrastructure)
        val arch = settings.arch.name
        val state =
            ClusterState(
                name = init.name,
                initConfig =
                    InitConfig(
                        dbInstances = init.resolvedDbCount,
                        stressInstances = 0,
                        instanceType = init.resolvedDbInstanceType,
                        azs = init.azs,
                        name = init.name,
                        open = init.open,
                        controlInstances = 0,
                        tags = init.tags,
                        dbArch = arch,
                        appArch = arch,
                        controlArch = arch,
                        telemetryRedirect = init.resolvedTelemetryRedirect,
                        tenant = init.tenant,
                        target = settings.target,
                    ),
                networkMode = NetworkMode.Direct,
                target = Target(profile.activeLocation()),
            )
        // The executor bound the directory to the profile before init ran; a failed save keeps the binding.
        clusterStateManager.replace(state)
        eventBus.emit(Event.Setup.InitializingDirectory)
        init.finish(state)
    }

    /** Makes the cluster, writes the workspace kubeconfig and waits until the nodes are `Ready`. */
    fun up() {
        val access = provisioning.provision()
        val minted = kubeconfig.mint(access)
        clusterStateManager.update { it.markInfrastructureUp() }
        eventBus.emit(Event.Provision.ManagedClusterReady(access.endpoint, minted.readyNodes, minted.file.absolutePath))
    }

    /**
     * Removes the cluster after the user confirms; a preview that finds nothing to remove asks
     * nothing. Only a teardown that leaves nothing deletes the kubeconfig and clears the recorded
     * infrastructure; one that leaves resources keeps both, so the next `down` can try again, and
     * fails naming them.
     *
     * @throws CommandFailedException when [down] uses an option only a VM destination has, the
     *   workspace has no state, the user declines, or resources remain
     */
    fun down(down: Down) {
        refuseVmOnly("down", VmOnlyOptions.DOWN.givenIn(down))
        if (!clusterStateManager.exists()) fail(Event.Teardown.NoManagedClusterState)
        eventBus.emit(Event.Teardown.Starting)
        val preview = teardown.teardown(TeardownRequest(dryRun = true, force = down.force, scope = CurrentCluster))
        val summary = preview.removed.joinToString("\n") { "  $it" }
        if (down.dryRun) {
            eventBus.emit(Event.Teardown.DryRunPreview(summary))
            return
        }
        val ask = !down.autoApprove && preview.removed.isNotEmpty()
        if (ask && !planner.confirm(summary)) fail(Event.Teardown.CancelledByUser)
        val outcome = teardown.teardown(TeardownRequest(dryRun = false, force = down.force, scope = CurrentCluster))
        if (outcome.remaining.isNotEmpty()) fail(Event.Teardown.CompletedWithErrors(outcome.remaining))
        WorkspaceKubeconfig.file(context.workingDirectory).deleteWithoutFollowingLinks()
        clusterStateManager.update { state ->
            state.updateInfrastructure { null }
            state.markInfrastructureDown()
        }
        eventBus.emit(Event.Teardown.ClusterStateMarkedDown)
        eventBus.emit(Event.Teardown.CompletedSuccessfully)
    }

    /** Prints what the provider says about the cluster, then its nodes as the workspace kubeconfig shows them. */
    fun status() {
        if (!clusterStateManager.exists()) {
            eventBus.emit(Event.Status.NoClusterState)
            return
        }
        val state = clusterStateManager.load()
        statusSections.sections(state).forEach { section ->
            println(
                buildString {
                    appendLine()
                    appendLine("=== ${section.title.uppercase()} ===")
                    section.lines.forEach { appendLine(it) }
                }.trimEnd(),
            )
        }
        println(ManagedNodeList.render(context.workingDirectory, state.initConfig?.dbInstances) { nodes.createClient() })
    }

    /** Refuses the [given] options, which a destination whose nodes the provider runs does not have. */
    private fun refuseVmOnly(
        command: String,
        given: List<String>,
    ) {
        if (given.isEmpty()) return
        fail(Event.Command.OptionsNotAvailable(command, given, profile.current().destination.displayName))
    }

    /**
     * `--clean` deletes `state.json`, the only record of what `up` made. While it records the
     * cluster's infrastructure, deleting it would leave the cluster running with nothing to tear it down.
     */
    private fun refuseRecordedInfrastructure() {
        if (!clusterStateManager.exists() || clusterStateManager.load().target?.infrastructure == null) return
        fail(Event.Setup.CleanRefusedRecordedInfrastructure(context.workingDirectory.absolutePath))
    }

    private fun fail(event: Event): Nothing {
        eventBus.emit(event)
        throw CommandFailedException(event.toDisplayString())
    }

    companion object {
        /** The managed commands when the active target's module binds [ClusterProvisioning], else null for the VM path. */
        fun bound(koin: Koin): ManagedClusterCommands? = koin.getOrNull<ClusterProvisioning>()?.let(::ManagedClusterCommands)
    }
}
