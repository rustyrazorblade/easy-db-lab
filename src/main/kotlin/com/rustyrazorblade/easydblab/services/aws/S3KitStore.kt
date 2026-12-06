package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.KitStoreLocations
import com.rustyrazorblade.easydblab.configuration.KitStoreVariables
import java.util.concurrent.ConcurrentHashMap

/**
 * The S3 adapter of the kit storage contract. It renders [KitStoreLocations] as S3's scheme,
 * virtual-hosted bucket URLs and regional endpoint, and names the node's instance role as the
 * credentials, so a kit on AWS reaches its objects with no key of its own.
 *
 * Each location's URL and region are the region of the bucket that holds it, because a client
 * must sign for the bucket's own region or S3 answers `AuthorizationHeaderMalformed`. The cluster's
 * data bucket is in the cluster's region. The account bucket need not be, so its region comes
 * from [bucketRegion], once per bucket for the life of this adapter.
 *
 * Before `init` records the region and the buckets (a kit command parsed in a new workspace), a
 * URL or endpoint that would need a missing value is empty, never a malformed host such as
 * `https://s3..amazonaws.com`.
 *
 * This is the only place that knows the `STORE_*` variables describe S3.
 *
 * @param bucketRegion the region of a bucket other than the cluster's data bucket (on AWS,
 *   [BucketRegion.of])
 */
class S3KitStore(
    private val bucketRegion: (String) -> String,
) : KitStore {
    private val regions = ConcurrentHashMap<String, String>()

    override fun variables(
        state: ClusterState,
        kitName: String,
    ): KitStoreVariables {
        val locations = KitStoreLocations.of(state, kitName)
        val dataRegion = regionOf(locations.data, state)
        val backupRegion = regionOf(locations.backups, state)
        return KitStoreVariables(
            scheme = SCHEME,
            bucket = locations.data.bucket,
            prefix = prefixOf(locations.data),
            url = urlOf(locations.data, dataRegion),
            backupBucket = locations.backups.bucket,
            backupPrefix = prefixOf(locations.backups),
            backupUrl = urlOf(locations.backups, backupRegion),
            endpoint = if (dataRegion.isBlank()) "" else "https://s3.$dataRegion.amazonaws.com",
            region = dataRegion,
            credentials = KitStoreVariables.NODE_IDENTITY,
        )
    }

    /** The region of [path]'s bucket: the cluster's for its data bucket or a bucket not yet known. */
    private fun regionOf(
        path: ClusterStoragePath,
        state: ClusterState,
    ): String =
        when (path.bucket) {
            "", state.dataBucket -> state.initConfig?.region.orEmpty()
            else -> regions.computeIfAbsent(path.bucket, bucketRegion)
        }

    private fun prefixOf(path: ClusterStoragePath): String = "${path.getKey()}/"

    private fun urlOf(
        path: ClusterStoragePath,
        region: String,
    ): String =
        when {
            path.bucket.isBlank() || region.isBlank() -> ""
            else -> "https://${path.bucket}.s3.$region.amazonaws.com/${prefixOf(path)}"
        }

    private companion object {
        const val SCHEME = "s3"
    }
}
