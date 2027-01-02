package com.rustyrazorblade.easydblab.commands.cassandra

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequireSSHKey
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.mixins.HostsMixin
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.services.CassandraService
import com.rustyrazorblade.easydblab.services.CassandraVersionCheck
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.SidecarService
import com.rustyrazorblade.easydblab.services.WorkloadLifecycle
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
 *
 * Like `cassandra start`, it refuses, before it touches any node, a targeted node with no version
 * or no JDK recorded. It selects no AxonOps agent: each node loads the agent its last start chose.
 */
@RequireProfileSetup
@RequireSSHKey
@RequiresProxy
@Command(
    name = "restart",
    description = ["Restart cassandra"],
)
class Restart : PicoBaseCommand() {
    private val cassandraService: CassandraService by inject()
    private val sidecarService: SidecarService by inject()
    private val hostOperationsService: HostOperationsService by inject()
    private val lifecycle: WorkloadLifecycle by inject()
    private val versionCheck: CassandraVersionCheck by inject()

    @Mixin
    var hosts = HostsMixin()

    override fun execute() {
        versionCheck.requireAssigned(clusterState, hosts.hostList, "restarting")
        val targets =
            hostOperationsService
                .filteredHosts(clusterState.hosts, ServerType.Database, hosts.hostList)
                .map { it.alias }
        eventBus.emit(Event.Cassandra.RestartingNodes(targets))

        hostOperationsService.withHosts(clusterState.hosts, ServerType.Database, hosts.hostList) { host ->
            cassandraService.restart(host.toHost()).getOrThrow()
        }
        lifecycle.started(ReservedDatastore.CASSANDRA.wireName)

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
