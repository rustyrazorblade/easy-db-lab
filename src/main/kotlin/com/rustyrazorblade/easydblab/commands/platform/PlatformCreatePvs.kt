package com.rustyrazorblade.easydblab.commands.platform

import com.rustyrazorblade.easydblab.Constants
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.mixins.HostsMixin
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.services.K8sService
import com.rustyrazorblade.easydblab.services.PersistentVolumeConfig
import com.rustyrazorblade.easydblab.services.PlatformPvTargets
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option

/**
 * `platform create-pvs`: creates a kit's local PersistentVolumes, one per node of a pool, each
 * pinned to its node by the ordinal in the node's alias.
 *
 * With `--hosts`, it creates only the named hosts' PVs and data directories, so a host added to a
 * running cluster gets its volume without touching the other nodes. It is safe to re-run: an
 * existing PV is kept.
 */
@RequireProfileSetup
@RequiresProxy
@Command(
    name = "create-pvs",
    description = ["Create per-kit local PersistentVolumes on cluster nodes"],
)
class PlatformCreatePvs : PicoBaseCommand() {
    private val k8sService: K8sService by inject()

    @Option(
        names = ["--kit"],
        description = ["Kit name (used as PV name prefix and disk path component)"],
        required = true,
    )
    lateinit var kit: String

    @Option(
        names = ["--size"],
        description = ["Storage size per PV (e.g. 100Gi, 500Gi)"],
        required = true,
    )
    lateinit var size: String

    @Option(
        names = ["--node-type"],
        description = ["Node pool to create PVs on: db or app (default: db)"],
    )
    var nodeType: String = "db"

    @Option(
        names = ["--pvc-name"],
        description = ["PVC template name to bind (default: data)"],
    )
    var pvcTemplateName: String = "data"

    @Mixin
    var hosts = HostsMixin()

    override fun execute() {
        val serverType = ServerType.from(nodeType)
        val controlHost =
            clusterState.getControlHost()
                ?: error("No control node found. Is the cluster running?")
        val poolHosts = clusterState.hosts[serverType].orEmpty()
        check(poolHosts.isNotEmpty()) { "No $nodeType nodes found in cluster state." }
        val targets = PlatformPvTargets.select(poolHosts, hosts.hostList)
        val localPath = "${Constants.K8s.DB_MOUNT_PATH}/$kit"

        eventBus.emit(Event.Platform.CreatingPvs(kit = kit, nodeType = nodeType, count = targets.size, size = size))

        // A PV's local path must exist on its node before a pod mounts it; a new host has none yet.
        targets.hosts.forEach { remoteOps.executeRemotely(host = it.toHost(), command = "sudo mkdir -p $localPath") }

        k8sService
            .createLocalPersistentVolumes(
                controlHost = controlHost,
                config =
                    PersistentVolumeConfig(
                        dbName = kit,
                        localPath = localPath,
                        ordinals = targets.ordinals,
                        storageSize = size,
                        storageClass = Constants.K8s.LOCAL_STORAGE_WFC_CLASS,
                        namespace = Constants.K8s.NAMESPACE,
                        volumeClaimTemplateName = pvcTemplateName,
                        nodeType = nodeType,
                    ),
            ).getOrElse { exception ->
                error("Failed to create PVs for $kit: ${exception.message}")
            }

        eventBus.emit(Event.Platform.PvsCreated(kit = kit, count = targets.size))
    }
}
