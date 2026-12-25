package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.commands.converters.PicoServerTypeConverter
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.services.requireKitName
import picocli.CommandLine.Command
import picocli.CommandLine.Option

/**
 * Deletes kit data directories directly from cluster node filesystems via SSH.
 *
 * Kit data lives on Local Persistent Volumes (LPVs) mounted at
 * [Constants.K8s.DB_MOUNT_PATH]/<kit> on each node. This command is an escape
 * hatch for wiping that data outside the normal kit uninstall lifecycle — for
 * example, when a kit's uninstall phase cannot run cleanly, or when you want to
 * reset data between test runs without fully reinstalling the cluster.
 *
 * For kits that declare a `platform-pvs-delete` uninstall step, the normal
 * `easy-db-lab <kit> uninstall` command handles this automatically.
 *
 * `--kit cassandra` clears the built-in Cassandra's directory and then makes it again, empty, with
 * the owner and mode node setup gives it. The data mount is owned by root, so the cassandra user
 * cannot make the directory itself, and the next `cassandra start` would fail without it.
 */
@RequireProfileSetup
@Command(
    name = "cleanup",
    description = ["Delete kit data directories from cluster nodes via SSH"],
    mixinStandardHelpOptions = true,
)
class Cleanup : PicoBaseCommand() {
    @Option(
        names = ["--kit"],
        description = ["Kit name (e.g. clickhouse, presto)"],
        required = true,
    )
    lateinit var kit: String

    @Option(
        names = ["--node-type"],
        description = ["Node pool to clean: db or stress (default: db)"],
        converter = [PicoServerTypeConverter::class],
    )
    var nodeType: ServerType = ServerType.Database

    override fun execute() {
        requireKitName(kit)

        val command = cleanupCommand("${Constants.K8s.DB_MOUNT_PATH}/$kit")

        for (node in clusterState.getHosts(nodeType)) {
            remoteOps.executeRemotely(host = node, command = command)
            eventBus.emit(Event.Cleanup.NodeCleaned(kit = kit, node = node.alias))
        }

        eventBus.emit(Event.Cleanup.Complete(kit = kit))
    }

    private fun cleanupCommand(dataPath: String): String =
        when (kit) {
            ReservedDatastore.CASSANDRA.wireName ->
                "sudo rm -rf $dataPath && sudo mkdir -p $dataPath && " +
                    "sudo chown ${Constants.Cassandra.DATA_DIR_OWNER} $dataPath && " +
                    "sudo chmod ${Constants.Cassandra.DATA_DIR_MODE} $dataPath"
            else -> "sudo rm -rf $dataPath"
        }
}
