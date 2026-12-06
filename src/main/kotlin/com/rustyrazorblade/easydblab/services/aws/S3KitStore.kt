package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.KitStoreLocations
import com.rustyrazorblade.easydblab.configuration.KitStoreVariables

/**
 * The S3 adapter of the kit storage contract. It renders [KitStoreLocations] as S3's scheme,
 * virtual-hosted bucket URLs and regional endpoint, and names the node's instance role as the
 * credentials, so a kit on AWS reaches its objects with no key of its own.
 *
 * This is the only place that knows the `STORE_*` variables describe S3.
 */
class S3KitStore : KitStore {
    override fun variables(
        state: ClusterState,
        kitName: String,
    ): KitStoreVariables {
        val locations = KitStoreLocations.of(state, kitName)
        val region = state.initConfig?.region.orEmpty()
        return KitStoreVariables(
            scheme = SCHEME,
            bucket = locations.data.bucket,
            prefix = prefixOf(locations.data),
            url = urlOf(locations.data, region),
            backupBucket = locations.backups.bucket,
            backupPrefix = prefixOf(locations.backups),
            backupUrl = urlOf(locations.backups, region),
            endpoint = "https://s3.$region.amazonaws.com",
            region = region,
            credentials = KitStoreVariables.NODE_IDENTITY,
        )
    }

    private fun prefixOf(path: ClusterStoragePath): String = "${path.getKey()}/"

    private fun urlOf(
        path: ClusterStoragePath,
        region: String,
    ): String = "https://${path.bucket}.s3.$region.amazonaws.com/${prefixOf(path)}"

    private companion object {
        const val SCHEME = "s3"
    }
}
