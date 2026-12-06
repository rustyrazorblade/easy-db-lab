package com.rustyrazorblade.easydblab.configuration

/**
 * The kit storage contract: where a kit keeps objects, as the `STORE_*` variables every kit
 * process, typed step and kit template receives (through [TemplateVariables]).
 *
 * A kit names its storage only through these variables, never a cloud's CLI, URI scheme or host
 * name, so the same kit runs on any provider whose adapter fills them. The provider's [KitStore]
 * adapter builds them; nothing here knows which cloud they describe.
 *
 * Two locations are described:
 * - the kit's data location ([bucket], [prefix], [url]): the cluster's data bucket under the kit's
 *   own prefix, which lives and dies with the cluster;
 * - the kit's backup location ([backupBucket], [backupPrefix], [backupUrl]): the account bucket
 *   under the kit's backups prefix, which outlives every cluster.
 *
 * @property scheme the store's kind, such as `s3`; a kit picks a client mode by it, never by a URI
 * @property bucket the bucket or container holding the kit's data
 * @property prefix the key prefix of the kit's data in [bucket], ending in `/`
 * @property url the HTTP URL of [prefix] in [bucket], ending in `/`, for clients that take one URL
 * @property backupBucket the bucket or container holding the kit's backups
 * @property backupPrefix the key prefix of the kit's backups in [backupBucket], ending in `/`
 * @property backupUrl the HTTP URL of [backupPrefix] in [backupBucket], ending in `/`
 * @property endpoint the store's service endpoint, for clients that take an endpoint and a bucket
 * @property region the store's region, for clients that sign requests by region; empty when it has none
 * @property credentials where a client gets credentials; [NODE_IDENTITY] means the node's own identity
 */
data class KitStoreVariables(
    val scheme: String,
    val bucket: String,
    val prefix: String,
    val url: String,
    val backupBucket: String,
    val backupPrefix: String,
    val backupUrl: String,
    val endpoint: String,
    val region: String,
    val credentials: String,
) {
    /** The variables keyed by their `STORE_*` names. */
    fun toMap(): Map<String, String> =
        mapOf(
            SCHEME to scheme,
            BUCKET to bucket,
            PREFIX to prefix,
            URL to url,
            BACKUP_BUCKET to backupBucket,
            BACKUP_PREFIX to backupPrefix,
            BACKUP_URL to backupUrl,
            ENDPOINT to endpoint,
            REGION to region,
            CREDENTIALS to credentials,
        )

    companion object {
        const val SCHEME = "STORE_SCHEME"
        const val BUCKET = "STORE_BUCKET"
        const val PREFIX = "STORE_PREFIX"
        const val URL = "STORE_URL"
        const val BACKUP_BUCKET = "STORE_BACKUP_BUCKET"
        const val BACKUP_PREFIX = "STORE_BACKUP_PREFIX"
        const val BACKUP_URL = "STORE_BACKUP_URL"
        const val ENDPOINT = "STORE_ENDPOINT"
        const val REGION = "STORE_REGION"
        const val CREDENTIALS = "STORE_CREDENTIALS"

        /** The [credentials] value for a node's own identity (on AWS, the instance role): no key is passed. */
        const val NODE_IDENTITY = "node-identity"

        /** Every variable of the contract. A kit arg may not take one of these names. */
        val NAMES: Set<String> =
            setOf(SCHEME, BUCKET, PREFIX, URL, BACKUP_BUCKET, BACKUP_PREFIX, BACKUP_URL, ENDPOINT, REGION, CREDENTIALS)
    }
}
