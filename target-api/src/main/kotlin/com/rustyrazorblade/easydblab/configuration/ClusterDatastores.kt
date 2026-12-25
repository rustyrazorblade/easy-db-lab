package com.rustyrazorblade.easydblab.configuration

/**
 * The provider-neutral port that resolves a reserved kit-ref value to connection details.
 *
 * A kit-ref arg names an installed kit, or one of the [ReservedDatastore]s the cluster provides
 * itself: the built-in Cassandra on the db nodes, or the cluster's OpenSearch domain. A kit cannot
 * read those from a `kit.yaml`, so the deployment target resolves them. Each target binds one
 * implementation (`AwsClusterDatastores` on AWS); root code sees only this port.
 */
fun interface ClusterDatastores {
    /** The connection details of [datastore] in the cluster [state], or why it is not available now. */
    fun resolve(
        state: ClusterState,
        datastore: ReservedDatastore,
    ): ClusterDatastore
}

/**
 * A datastore the cluster provides itself, named by a reserved kit-ref value. [wireName] is that
 * value: what a user types (`--target cassandra`) and, for Cassandra, its `runningKits` entry.
 */
enum class ReservedDatastore(
    val wireName: String,
) {
    CASSANDRA("cassandra"),
    OPENSEARCH("opensearch"),
    ;

    companion object {
        /** The datastore whose wire name is exactly [value], case included; null for any other value. */
        fun fromWireName(value: String): ReservedDatastore? = entries.firstOrNull { it.wireName == value }
    }
}

/** What [ClusterDatastores.resolve] found for a [ReservedDatastore]. */
sealed interface ClusterDatastore {
    /** A CQL datastore: every contact host, the native port and the datacenter the driver uses. */
    data class Cql(
        val hosts: List<String>,
        val port: Int,
        val datacenter: String,
    ) : ClusterDatastore

    /**
     * An OpenSearch datastore at [url]. [signing] is an opaque token the provider defines (`aws-sigv4`
     * on AWS); empty means requests are not signed. [region] is the signing region, empty without one.
     */
    data class OpenSearch(
        val url: String,
        val signing: String,
        val region: String,
    ) : ClusterDatastore

    /** The datastore cannot be used now, for [reason]; [remedy] tells the user what to run. */
    data class Unavailable(
        val reason: String,
        val remedy: String,
    ) : ClusterDatastore
}
