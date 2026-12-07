package com.rustyrazorblade.easydblab.configuration

/**
 * The port that fills the kit storage contract ([KitStoreVariables]) for a kit of a cluster.
 *
 * Each provider has one adapter (on AWS, `services.aws.S3KitStore`). It renders the provider's
 * scheme, endpoint and URLs for the locations [KitStoreLocations] picks, so a kit and the CLI
 * always agree on where a kit's objects are, and no kit names a cloud.
 */
fun interface KitStore {
    /** The `STORE_*` variables for the kit [kitName] of [state]'s cluster. */
    fun variables(
        state: ClusterState,
        kitName: String,
    ): KitStoreVariables

    companion object {
        /**
         * A store that names no location: every variable is empty. For a caller that needs the
         * other kit variables only, such as subcommand registration, which every command runs and
         * which must not ask the provider anything.
         */
        val NONE: KitStore =
            KitStore { _, _ ->
                KitStoreVariables(
                    scheme = "",
                    bucket = "",
                    prefix = "",
                    url = "",
                    backupBucket = "",
                    backupPrefix = "",
                    backupUrl = "",
                    endpoint = "",
                    region = "",
                    credentials = "",
                )
            }
    }
}

/**
 * Where a kit's objects live, as provider-neutral paths: the part of the kit storage contract that
 * does not depend on the provider. Every [KitStore] adapter renders its variables from these paths,
 * and the CLI checks a kit's backups at [backups].
 *
 * @property data the kit's data: `<data bucket>/<kit>`, or under the account bucket when the
 *   cluster has no data bucket
 * @property backups the kit's backups: `<account bucket>/<kit>-backups`, outside every cluster prefix
 */
data class KitStoreLocations(
    val data: ClusterStoragePath,
    val backups: ClusterStoragePath,
) {
    companion object {
        /** The locations of the kit [kitName] of [state]'s cluster. A bucket not yet known is blank. */
        fun of(
            state: ClusterState,
            kitName: String,
        ): KitStoreLocations {
            val accountBucket = state.s3Bucket.orEmpty()
            return KitStoreLocations(
                data = ClusterStoragePath.root(state.dataBucket.ifBlank { accountBucket }).resolve(kitName),
                backups = ClusterStoragePath.kitBackupsRoot(accountBucket, kitName),
            )
        }
    }
}
