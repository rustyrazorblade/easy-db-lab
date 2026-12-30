package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestinationAccess
import com.rustyrazorblade.easydblab.configuration.profile.aws.aws
import com.rustyrazorblade.easydblab.configuration.profile.aws.withAws
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdminClient
import io.github.oshai.kotlinlogging.KotlinLogging
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import software.amazon.awssdk.services.s3.S3Client

/**
 * Return value from [AwsS3BucketService.configureDataBucket].
 */
data class DataBucketConfig(
    val bucketName: String,
    val metricsConfigId: String,
)

/**
 * The AWS target's S3 bucket service: the [S3BucketAdmin] operations of [S3BucketAdminClient] on
 * the profile's [S3Client], plus the account-bucket and per-cluster data-bucket workflows built from
 * them. Commands use this service for bucket work.
 */
class AwsS3BucketService(
    s3Client: S3Client,
    accountIdentity: AccountIdentity,
) : S3BucketAdmin by S3BucketAdminClient(s3Client, accountIdentity::getAccountId),
    KoinComponent {
    private val eventBus: EventBus by inject()
    private val profileStore: ProfileStore by inject()
    private val awsDestination: AwsDestinationAccess by inject()
    private val context: Context by inject()

    /**
     * Ensures the account-level S3 bucket exists and is recorded in the profile, creating it when
     * the saved profile names none. Idempotent: returns the saved bucket name if already set.
     *
     * It reads the profile as saved now, never a copy taken earlier, so a later call in the same
     * command creates no second bucket. Two commands that both find no bucket at once can each
     * create one; the save keeps whichever was saved first, and every later command uses it.
     *
     * This lets profiles that predate (or never completed) bucket setup migrate automatically —
     * `up` and the AMI build path call this so the bucket (and the S3 build cache it backs) come
     * online without re-running `profile setup`.
     *
     * It reads nothing from S3 for a bucket already set, because path resolution calls it often.
     * The setup paths add a missing marker tag with [ensureMarkerTags].
     */
    fun ensureAccountBucket(): String = awsDestination.current().accountBucket.ifBlank { createAccountBucket() }

    /**
     * [ensureAccountBucket], then [ensureMarkerTags] on a bucket the profile already named. A
     * bucket made by this call already carries every marker, so it is not read back.
     */
    fun ensureMarkedAccountBucket(): String {
        val saved = awsDestination.current().accountBucket
        if (saved.isBlank()) return createAccountBucket()
        ensureMarkerTags(saved)
        return saved
    }

    private fun createAccountBucket(): String {
        eventBus.emit(Event.Setup.S3BucketCreating)
        val bucketName = AccountBucketCreator(this).create(context.profile, profileStore.load().email)
        // The policy grants the VM instance and EMR roles, which only this target creates.
        putBucketPolicy(bucketName)
        // Another command may have saved its bucket while this one was creating; the saved one wins,
        // so every command uses the bucket the profile names.
        val saved =
            profileStore
                .update { profile -> profile.withAws { it.copy(accountBucket = it.accountBucket.ifBlank { bucketName }) } }
                .aws
                .accountBucket
        eventBus.emit(
            if (saved == bucketName) Event.Setup.S3BucketCreated(bucketName) else Event.Setup.S3BucketUnused(bucketName, saved),
        )
        return saved
    }

    /**
     * Adds every marker tag ([Constants.Vpc.MARKER_TAGS]) that [bucketName] lacks, keeping its
     * other tags. PutBucketTagging replaces the whole set, so the current set is read first and
     * written back merged; a bucket with no tags at all (`NoSuchTagSet`) starts from an empty set.
     * Nothing is written when every marker is already there.
     */
    fun ensureMarkerTags(bucketName: String) {
        val current = bucketTags(bucketName)
        val merged = current + Constants.Vpc.MARKER_TAGS
        if (merged == current) {
            return
        }
        tagBucket(bucketName, merged)
        log.info { "Added the missing marker tags to S3 bucket: $bucketName" }
    }

    /**
     * Creates and fully configures a per-cluster data bucket.
     *
     * Orchestrates: bucket creation, policy application, tagging,
     * and CloudWatch request metrics enablement.
     */
    fun configureDataBucket(
        bucketName: String,
        clusterId: String,
        clusterName: String,
        metricsConfigId: String,
    ): DataBucketConfig {
        eventBus.emit(Event.S3.DataBucketCreating(bucketName))
        createBucket(bucketName)
        putBucketPolicy(bucketName)
        tagBucket(
            bucketName,
            Constants.Vpc.MARKER_TAGS +
                mapOf(
                    AwsConstants.S3.CLUSTER_ID_TAG_KEY to clusterId,
                    AwsConstants.S3.CLUSTER_NAME_TAG_KEY to clusterName,
                ),
        )
        eventBus.emit(Event.S3.DataBucketCreated(bucketName))

        enableBucketRequestMetrics(bucketName, null, metricsConfigId)
        eventBus.emit(Event.S3.MetricsEnabled(bucketName))

        return DataBucketConfig(bucketName, metricsConfigId)
    }

    /**
     * Tears down a per-cluster data bucket by disabling its request metrics. The bucket's objects
     * are the owner's data, so no expiry is set and nothing is deleted.
     */
    fun teardownDataBucket(
        bucketName: String,
        metricsConfigId: String,
    ) {
        disableBucketRequestMetrics(bucketName, metricsConfigId)
    }

    private companion object {
        private val log = KotlinLogging.logger {}
    }
}
