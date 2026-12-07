package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.update
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import io.github.oshai.kotlinlogging.KotlinLogging

/**
 * Makes the account bucket ready for a cluster before `up` provisions anything: the account and
 * per-cluster data buckets, the role and bucket policies, and the account bucket's region in the
 * cluster state. It exists so `up` delegates the whole bucket step to one place.
 *
 * @param bucketRegion the region of a bucket (on AWS, [BucketRegion.of]). The account bucket need
 *   not be in the cluster's region; recording it here, once, lets every kit command render its
 *   storage URLs from the state with no S3 call.
 */
class AccountBucketSetup(
    private val s3BucketService: AwsS3BucketService,
    private val clusterStateManager: ClusterStateManager,
    private val eventBus: EventBus,
    private val awsResourceSetup: AWSResourceSetupService,
    private val bucketRegion: (String) -> String,
) {
    private companion object {
        private val log = KotlinLogging.logger {}
    }

    /**
     * Configures the buckets for [state], saving it when they change, re-applies the policies, and
     * gives the account bucket any marker tag it lacks (one made before `easy_db_lab` existed).
     */
    fun prepare(state: ClusterState) {
        configureBuckets(state)
        val accountBucket = requireBucket(state)
        recordAccountBucketRegion(state, accountBucket)
        reapplyPolicies(accountBucket)
        s3BucketService.ensureMarkerTags(accountBucket)
    }

    /**
     * Configures the account-level S3 bucket and per-cluster data bucket.
     * Uses the bucket name from the user profile (set during profile setup).
     * Applies bucket policy for IAM role access.
     * Creates a per-cluster data bucket for ClickHouse data and CloudWatch metrics.
     */
    private fun configureBuckets(state: ClusterState) {
        if (!state.s3Bucket.isNullOrBlank() && state.dataBucket.isNotBlank()) {
            log.info { "S3 buckets already configured: account=${state.s3Bucket}, data=${state.dataBucket}" }
            return
        }

        // Ensure-or-create the account bucket (migrates profiles that never had one saved)
        val accountBucket = s3BucketService.ensureAccountBucket()

        // Configure account-level bucket
        eventBus.emit(Event.S3.BucketUsing(accountBucket))
        s3BucketService.putBucketPolicy(accountBucket)
        clusterStateManager.update(state) { it.s3Bucket = accountBucket }
        eventBus.emit(Event.S3.BucketConfigured(accountBucket, state.clusterPrefix()))

        // Configure per-cluster data bucket
        s3BucketService.configureDataBucket(
            bucketName = state.dataBucketName(),
            clusterId = state.clusterId,
            clusterName = state.name,
            metricsConfigId = state.metricsConfigId(),
        )

        clusterStateManager.update(state) { it.dataBucket = it.dataBucketName() }
    }

    /** Records [accountBucket]'s region when the state has none yet. */
    private fun recordAccountBucketRegion(
        state: ClusterState,
        accountBucket: String,
    ) {
        if (state.accountBucketRegion.isNotBlank()) return
        val region = bucketRegion(accountBucket)
        clusterStateManager.update(state) { it.accountBucketRegion = region }
    }

    /**
     * The account bucket [configureBuckets] set. That method is responsible for ensuring one
     * exists; this is the assertion that it did, so a bug there fails loudly here rather than
     * silently skipping registry TLS configuration and kubeconfig backup later.
     */
    private fun requireBucket(state: ClusterState): String {
        val bucket = state.s3Bucket
        if (bucket.isNullOrBlank()) {
            eventBus.emit(Event.Provision.S3BucketRequired(state.name))
            error("An S3 bucket is required to provision a cluster.")
        }
        return bucket
    }

    /**
     * Re-applies the instance role's inline policies (S3Access and SessionManagerInstance) and the
     * account bucket policy, so a role created by an older version and the bucket carry the latest
     * permissions and delete denies. Both are idempotent: PutRolePolicy and PutBucketPolicy leave
     * the same end state however often they run.
     */
    private fun reapplyPolicies(bucket: String) {
        eventBus.emit(Event.Provision.IamUpdating)
        awsResourceSetup.reapplyInstanceRolePolicies()
        s3BucketService.putBucketPolicy(bucket)
        log.debug { "Instance role and bucket policies re-applied successfully" }
    }
}
