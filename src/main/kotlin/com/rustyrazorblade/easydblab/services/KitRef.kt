package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ReservedDatastore

/**
 * The value of a kit-ref arg, parsed: a datastore the cluster provides itself, or an installed kit.
 *
 * Only the exact lowercase wire names (`cassandra`, `opensearch`) are [Reserved]. Any other value
 * is an [Installed] kit name, checked with [requireInstallableKitName], which refuses the reserved
 * names in any other case, so `Cassandra` never reaches the file system.
 */
sealed interface KitRef {
    /** The reserved [datastore], resolved by the deployment target's `ClusterDatastores`. */
    data class Reserved(
        val datastore: ReservedDatastore,
    ) : KitRef {
        /** The one map from a reserved name to the endpoint type it serves. */
        val endpointType: KitEndpoint.EndpointType
            get() =
                when (datastore) {
                    ReservedDatastore.CASSANDRA -> KitEndpoint.EndpointType.CQL
                    ReservedDatastore.OPENSEARCH -> KitEndpoint.EndpointType.OPENSEARCH
                }
    }

    /** The installed kit whose workspace directory is [name]. */
    data class Installed(
        val name: String,
    ) : KitRef

    companion object {
        /**
         * Parses the kit-ref [value].
         *
         * @throws IllegalArgumentException when [value] is neither reserved nor an installable kit name
         */
        fun parse(value: String): KitRef =
            ReservedDatastore.fromWireName(value)?.let(::Reserved)
                ?: Installed(requireInstallableKitName(value))
    }
}
