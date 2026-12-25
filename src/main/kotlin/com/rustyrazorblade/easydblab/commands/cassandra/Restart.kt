package com.rustyrazorblade.easydblab.commands.cassandra

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.mixins.HostsMixin
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.services.CassandraService
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.KitHookExecutor
import com.rustyrazorblade.easydblab.services.SidecarService
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin

/**
 * Restart cassandra on all db nodes, or on the `--hosts` subset.
 *
 * A restart starts a stopped Cassandra, so it finishes as `cassandra start` does: it records
 * Cassandra as running and then fires the kits' post-start hooks for it. With a `--hosts` subset,
 * both commands record Cassandra as running for the whole cluster; the cluster state tracks the
 * workload, not each node, and the reserved `cassandra` target names every db node.
 */
@RequireProfileSetup
@RequiresProxy
@Command(
    name = "restart",
    description = ["Restart cassandra"],
)
class Restart : PicoBaseCommand() {
    private val cassandraService: CassandraService by inject()
    private val sidecarService: SidecarService by inject()
    private val hostOperationsService: HostOperationsService by inject()
    private val kitHookExecutor: KitHookExecutor by inject()

    @Mixin
    var hosts = HostsMixin()

    override fun execute() {
        eventBus.emit(Event.Cassandra.RestartingAllNodes)

        hostOperationsService.withHosts(clusterState.hosts, ServerType.Database, hosts.hostList) { host ->
            cassandraService.restart(host.toHost()).getOrThrow()
        }
        // The reserved `cassandra` kit-ref target is usable only while this entry is there, and a
        // kit's post-start hook must see it, so the record comes before the hooks.
        clusterStateManager.addRunningWorkload(ReservedDatastore.CASSANDRA.wireName)
        kitHookExecutor.firePostKitStart(ReservedDatastore.CASSANDRA.wireName)

        restartSidecar()
    }

    private fun restartSidecar() {
        val controlHost = clusterState.getControlHost() ?: return
        eventBus.emit(Event.Cassandra.SidecarRestarting)
        sidecarService
            .restart(controlHost)
            .onSuccess {
                eventBus.emit(Event.Cassandra.SidecarRestarted)
            }.onFailure { e ->
                eventBus.emit(Event.Cassandra.SidecarRestartFailed("${e.message}"))
            }
    }
}
