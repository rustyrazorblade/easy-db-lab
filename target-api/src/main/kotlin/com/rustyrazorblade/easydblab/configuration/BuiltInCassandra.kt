package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.common.Constants

/**
 * How a CQL client reaches the built-in Cassandra: its contact [hosts] and the local [datacenter].
 */
data class CqlContact(
    val hosts: List<String>,
    val datacenter: String,
)

/**
 * The contact points and datacenter of the built-in Cassandra on this cluster's db nodes: every db
 * node's private IP, sorted, and the cluster's region as the datacenter. Null when the cluster has
 * no db node. It names every db node whether or not Cassandra is up on it; it does not probe
 * liveness, and the CQL driver finds the live nodes from the contact points.
 *
 * The datacenter is the region because `cassandra write-config` sets `Ec2Snitch`, which names the
 * DC after the region (see the snitch line in `WriteConfig`). A snitch change must change this rule;
 * `WriteConfigTest` fails when the written snitch is not `Ec2Snitch`.
 *
 * @throws IllegalStateException when there are db nodes and the state records no region
 */
fun ClusterState.builtInCqlContact(): CqlContact? {
    val dbHosts = hosts[ServerType.Database].orEmpty()
    if (dbHosts.isEmpty()) return null
    return CqlContact(hosts = dbHosts.map { it.privateIp }.sorted(), datacenter = region())
}

/**
 * The one rule for the reserved `cassandra` kit-ref target, shared by every deployment target.
 *
 * The built-in Cassandra is usable only while `cassandra` is in `runningKits`: `cassandra start` and
 * `cassandra restart` add it, and `cassandra stop` removes it once no db node runs Cassandra. Db
 * nodes that run another database, or a stopped Cassandra, are refused here, before a kit phase
 * dials a native port nothing listens on.
 */
object BuiltInCassandra {
    /** The built-in Cassandra of [state], or why it is not available. */
    fun datastore(state: ClusterState): ClusterDatastore {
        val contact =
            state.builtInCqlContact()
                ?: return ClusterDatastore.Unavailable(reason = "no db nodes in this cluster", remedy = "Create the cluster with db nodes")
        if (ReservedDatastore.CASSANDRA.wireName !in state.runningKits) {
            return ClusterDatastore.Unavailable(reason = "Cassandra is not running", remedy = "Run 'cassandra start'")
        }
        return ClusterDatastore.Cql(
            hosts = contact.hosts,
            port = Constants.NodeTuning.CASSANDRA_NATIVE_PORT,
            datacenter = contact.datacenter,
        )
    }
}
