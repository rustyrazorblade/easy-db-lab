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
 * Where the built-in Cassandra on this cluster's db nodes is, by the one rule both
 * [builtInCqlContact] and [BuiltInCassandra.datastore] use: every db node's private IP, sorted, and
 * the cluster's region as the datacenter. It names every db node whether or not Cassandra is up on
 * it; it does not probe liveness, and the CQL driver finds the live nodes from the contact points.
 *
 * The datacenter is the region because `cassandra write-config` sets `Ec2Snitch`, which names the
 * DC after the region (see the snitch line in `WriteConfig`). A snitch change must change this rule;
 * `WriteConfigTest` fails when the written snitch is not `Ec2Snitch`.
 */
sealed interface BuiltInCqlLookup {
    /** The cluster has no db node. */
    data object NoDbNodes : BuiltInCqlLookup

    /** The cluster has db nodes, and its state records no region, so the datacenter is unknown. */
    data object NoRegion : BuiltInCqlLookup

    /** The built-in Cassandra's [contact]. */
    data class Found(
        val contact: CqlContact,
    ) : BuiltInCqlLookup
}

/** The built-in Cassandra of this state, by the one rule described on [BuiltInCqlLookup]. */
fun ClusterState.builtInCqlLookup(): BuiltInCqlLookup {
    val contactHosts = hosts[ServerType.Database].orEmpty().map { it.privateIp }.sorted()
    val region = target?.location?.region
    return when {
        contactHosts.isEmpty() -> BuiltInCqlLookup.NoDbNodes
        region == null -> BuiltInCqlLookup.NoRegion
        else -> BuiltInCqlLookup.Found(CqlContact(hosts = contactHosts, datacenter = region))
    }
}

/**
 * The contact points and datacenter of the built-in Cassandra ([builtInCqlLookup]), or null when
 * the cluster has no db node.
 *
 * @throws IllegalStateException when there are db nodes and the state records no region
 */
fun ClusterState.builtInCqlContact(): CqlContact? =
    when (val lookup = builtInCqlLookup()) {
        BuiltInCqlLookup.NoDbNodes -> null
        BuiltInCqlLookup.NoRegion -> error(NO_REGION_REASON.replaceFirstChar { it.uppercase() })
        is BuiltInCqlLookup.Found -> lookup.contact
    }

private const val NO_REGION_REASON = "the cluster state records no region, so the Cassandra datacenter is unknown"

/**
 * The one rule for the reserved `cassandra` kit-ref target, shared by every deployment target.
 *
 * The built-in Cassandra is usable only while `cassandra` is in `runningKits`: `cassandra start` and
 * `cassandra restart` add it, and `cassandra stop` removes it once no db node runs Cassandra. Db
 * nodes that run another database, or a stopped Cassandra, are refused here, before a kit phase
 * dials a native port nothing listens on.
 */
object BuiltInCassandra {
    /**
     * The built-in Cassandra of [state], or why it is not available. It never throws: a state with
     * db nodes and no recorded region is [ClusterDatastore.Unavailable] too, so a kit phase reports
     * it as an unserved target with a remedy.
     *
     * The datacenter is the region because `cassandra write-config` writes `Ec2Snitch`. The test
     * `WriteConfigTest` (`the written snitch is Ec2Snitch, ...`) fails when the snitch changes, and
     * this rule must change with it.
     */
    fun datastore(state: ClusterState): ClusterDatastore =
        when (val lookup = state.builtInCqlLookup()) {
            BuiltInCqlLookup.NoDbNodes ->
                ClusterDatastore.Unavailable(reason = "no db nodes in this cluster", remedy = "Create the cluster with db nodes")
            BuiltInCqlLookup.NoRegion ->
                ClusterDatastore.Unavailable(
                    reason = NO_REGION_REASON,
                    remedy = "Run 'init' in this workspace to record the cluster's location",
                )
            is BuiltInCqlLookup.Found ->
                when (ReservedDatastore.CASSANDRA.wireName in state.runningKits) {
                    true ->
                        ClusterDatastore.Cql(
                            hosts = lookup.contact.hosts,
                            port = Constants.NodeTuning.CASSANDRA_NATIVE_PORT,
                            datacenter = lookup.contact.datacenter,
                        )
                    false -> ClusterDatastore.Unavailable(reason = "Cassandra is not running", remedy = "Run 'cassandra start'")
                }
        }
}
