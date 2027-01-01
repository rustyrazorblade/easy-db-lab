package com.rustyrazorblade.easydblab.commands.cassandra

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequireSSHKey
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.mixins.HostsMixin
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.services.CassandraService
import com.rustyrazorblade.easydblab.services.CassandraVersionCheck
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.SidecarService
import com.rustyrazorblade.easydblab.services.WorkloadLifecycle
import com.rustyrazorblade.easydblab.services.cassandraversions.AxonOpsAgents
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option

/**
 * Start cassandra on all db nodes, or on the `--hosts` subset, via service command.
 *
 * It then records Cassandra as running and fires the kits' post-start hooks for it, as
 * `cassandra restart` does. With a `--hosts` subset, both commands record Cassandra as running for
 * the whole cluster; the cluster state tracks the workload, not each node.
 */
@RequireProfileSetup
@RequireSSHKey
@RequiresProxy
@Command(
    name = "start",
    description = ["Start cassandra on all nodes via service command"],
)
class Start : PicoBaseCommand() {
    private val profile: ProfileAccess by inject()
    private val cassandraService: CassandraService by inject()
    private val sidecarService: SidecarService by inject()
    private val hostOperationsService: HostOperationsService by inject()
    private val lifecycle: WorkloadLifecycle by inject()
    private val versionCheck: CassandraVersionCheck by inject()
    private val axonOpsAgents: AxonOpsAgents by inject()

    companion object {
        private const val DEFAULT_SLEEP_BETWEEN_STARTS_SECONDS = 120L
        const val DEFAULT_SIDECAR_IMAGE = "ghcr.io/apache/cassandra-sidecar:latest"
    }

    @Option(names = ["--sleep"], description = ["Time to sleep between starts in seconds"])
    var sleep: Long = DEFAULT_SLEEP_BETWEEN_STARTS_SECONDS

    @Option(
        names = ["--sidecar-image"],
        description = ["Container image for the Cassandra sidecar DaemonSet (default: $DEFAULT_SIDECAR_IMAGE)"],
    )
    var sidecarImage: String = DEFAULT_SIDECAR_IMAGE

    @Option(
        names = ["--skip-axonops"],
        description = ["Start Cassandra with no AxonOps agent this time, and do not start axon-agent"],
    )
    var skipAxonOps: Boolean = false

    @Mixin
    var hosts = HostsMixin()

    override fun execute() {
        versionCheck.requireAssigned(clusterState, hosts.hostList, "starting")
        val withAxonOps = profile.current().isAxonOpsEnabled && !skipAxonOps
        selectAxonOpsAgents(withAxonOps)

        hostOperationsService.withHosts(clusterState.hosts, ServerType.Database, hosts.hostList) { host ->
            val h = host.toHost()
            eventBus.emit(Event.Cassandra.Starting(h.alias))
            // start() defaults to wait=true, which includes waiting for UP/NORMAL
            cassandraService.start(h).getOrThrow()
        }

        // Deploy cassandra-sidecar DaemonSet via K3s
        val controlHost = clusterState.getControlHost()
        if (controlHost != null) {
            sidecarService
                .deploy(controlHost, sidecarImage)
                .onFailure { e ->
                    eventBus.emit(Event.Cassandra.SidecarStartFailed("${e.message}"))
                }
        }

        // Start axon-agent on Cassandra nodes if configured
        if (withAxonOps) {
            eventBus.emit(Event.Cassandra.AxonAgentStarting)
            hostOperationsService.withHosts(clusterState.hosts, ServerType.Database, hosts.hostList, parallel = true) { host ->
                remoteOps.executeRemotely(host.toHost(), "sudo systemctl start axon-agent")
            }
        }

        // Inform user about AxonOps Workbench configuration if it exists
        val axonOpsWorkbenchFile = context.workspaceFile(Constants.Workspace.AXONOPS_CONFIG_FILE)
        if (axonOpsWorkbenchFile.exists()) {
            eventBus.emit(
                Event.Cassandra.AxonOpsWorkbenchInfo(
                    profile
                        .current()
                        .axonOps
                        ?.org
                        .orEmpty(),
                ),
            )
        }

        lifecycle.started(ReservedDatastore.CASSANDRA.wireName)
    }

    /**
     * Before Cassandra starts on any node, names in each node's systemd drop-in the AxonOps agent
     * that start loads: with AxonOps on, the agent installed for the node's release and JDK, and
     * when any node has none, nothing starts; else no agent.
     */
    private fun selectAxonOpsAgents(withAxonOps: Boolean) {
        val targets = hostOperationsService.filteredHosts(clusterState.hosts, ServerType.Database, hosts.hostList)
        val unavailable = axonOpsAgents.selectForStart(targets, clusterState, withAxonOps)
        if (unavailable.isNotEmpty()) {
            unavailable.forEach { eventBus.emit(it.error) }
            throw CommandFailedException("cassandra start: no AxonOps agent on ${unavailable.joinToString(", ") { it.host.alias }}")
        }
    }
}
