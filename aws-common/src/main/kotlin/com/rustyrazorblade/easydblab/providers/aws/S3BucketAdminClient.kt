package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.Constants
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.DeleteBucketMetricsConfigurationRequest
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest
import software.amazon.awssdk.services.s3.model.GetBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.MetricsConfiguration
import software.amazon.awssdk.services.s3.model.MetricsFilter
import software.amazon.awssdk.services.s3.model.PutBucketMetricsConfigurationRequest
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.PutBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.Tag
import software.amazon.awssdk.services.s3.model.Tagging

/**
 * The [S3BucketAdmin] adapter on [S3Client]: the bucket calls every AWS target shares, with no
 * profile read and no event. `:target-aws`'s `AwsS3BucketService` builds its profile workflows on
 * it, and a target that holds no Koin binding of an S3 client (EKS profile setup) builds one from
 * [AWSClientFactory.createBucketAdmin] with the credentials it has just checked.
 *
 * @param accountId the account the bucket policy names its role principals in; read only by
 *   [putBucketPolicy]
 * @param owned what [close] releases: the client [AWSClientFactory] built for this adapter, or
 *   nothing when the caller shares its client
 */
class S3BucketAdminClient(
    private val s3Client: S3Client,
    private val accountId: () -> String,
    private val owned: AutoCloseable = AutoCloseable { },
) : S3BucketAdmin {
    override fun close() = owned.close()

    override fun createBucket(bucketName: String): String {
        requireValidBucketName(bucketName)

        try {
            s3Client.createBucket(CreateBucketRequest.builder().bucket(bucketName).build())
            log.info { "Created S3 bucket: $bucketName" }
        } catch (e: BucketAlreadyOwnedByYouException) {
            log.info { "S3 bucket already exists and is owned by you: $bucketName" }
        } catch (e: BucketAlreadyExistsException) {
            log.info { "S3 bucket already exists: $bucketName" }
        } catch (e: S3Exception) {
            log.error(e) { "Failed to create S3 bucket: $bucketName - ${e.message}" }
            throw e
        }

        return bucketName
    }

    override fun putBucketPolicy(bucketName: String) {
        requireValidBucketName(bucketName)

        val bucketPolicy = AWSPolicy.Inline.S3BucketPolicy(accountId(), bucketName).toJson()
        val request =
            PutBucketPolicyRequest
                .builder()
                .bucket(bucketName)
                .policy(bucketPolicy)
                .build()

        try {
            // The policy references the just-created IAM roles as principals. IAM is eventually
            // consistent, so S3 may briefly reject the policy with "Invalid principal in policy"
            // until the roles propagate. Retry with backoff so this resolves itself.
            withS3BucketPolicyRetry("put-bucket-policy") {
                s3Client.putBucketPolicy(request)
            }
            log.info { "\u2713 Applied S3 bucket policy granting access to all 3 IAM roles: $bucketName" }
        } catch (e: S3Exception) {
            log.error(e) { "Failed to apply S3 bucket policy: $bucketName - ${e.message}" }
            val isPrincipalPropagation =
                e.awsErrorDetails()?.errorCode() == "MalformedPolicy" ||
                    e.message?.contains("Invalid principal") == true
            if (isPrincipalPropagation) {
                throw IllegalStateException(
                    "Could not apply the S3 bucket policy because the easy-db-lab IAM roles are not yet " +
                        "visible to S3 (IAM propagation delay). Wait a moment and re-run profile setup.",
                    e,
                )
            }
            throw e
        }
    }

    override fun tagBucket(
        bucketName: String,
        tags: Map<String, String>,
    ) {
        requireValidBucketName(bucketName)

        val s3Tags =
            tags.map { (key, value) ->
                Tag
                    .builder()
                    .key(key)
                    .value(value)
                    .build()
            }
        val request =
            PutBucketTaggingRequest
                .builder()
                .bucket(bucketName)
                .tagging(Tagging.builder().tagSet(s3Tags).build())
                .build()

        s3Client.putBucketTagging(request)
        log.info { "\u2713 Applied tags to S3 bucket: $bucketName (${tags.keys.joinToString(", ")})" }
    }

    override fun bucketTags(bucketName: String): Map<String, String> =
        try {
            s3Client
                .getBucketTagging(GetBucketTaggingRequest.builder().bucket(bucketName).build())
                .tagSet()
                .associate { it.key() to it.value() }
        } catch (e: S3Exception) {
            if (e.awsErrorDetails()?.errorCode() != NO_SUCH_TAG_SET) throw e
            emptyMap()
        }

    override fun enableBucketRequestMetrics(
        bucketName: String,
        prefix: String?,
        configId: String,
    ) {
        val metricsConfigBuilder = MetricsConfiguration.builder().id(configId)
        if (prefix != null) {
            metricsConfigBuilder.filter(MetricsFilter.builder().prefix(prefix).build())
        }

        val request =
            PutBucketMetricsConfigurationRequest
                .builder()
                .bucket(bucketName)
                .id(configId)
                .metricsConfiguration(metricsConfigBuilder.build())
                .build()

        val retry = Retry.of("s3-enable-bucket-metrics", RetryUtil.createAwsRetryConfig<Unit>())
        Retry
            .decorateRunnable(retry) {
                s3Client.putBucketMetricsConfiguration(request)
                log.info { "Enabled S3 request metrics on bucket: $bucketName (prefix: ${prefix ?: "whole-bucket"})" }
            }.run()
    }

    override fun disableBucketRequestMetrics(
        bucketName: String,
        configId: String,
    ) {
        val request =
            DeleteBucketMetricsConfigurationRequest
                .builder()
                .bucket(bucketName)
                .id(configId)
                .build()

        try {
            val retry = Retry.of("s3-disable-bucket-metrics", RetryUtil.createAwsRetryConfig<Unit>())
            Retry
                .decorateRunnable(retry) {
                    s3Client.deleteBucketMetricsConfiguration(request)
                }.run()
            log.info { "Disabled S3 request metrics on bucket: $bucketName (configId: $configId)" }
        } catch (e: S3Exception) {
            if (e.statusCode() == Constants.HttpStatus.NOT_FOUND) {
                log.info { "No metrics configuration found on bucket: $bucketName for configId: $configId (already disabled)" }
            } else {
                throw e
            }
        }
    }

    override fun findDataBuckets(): List<String> =
        s3Client
            .listBuckets()
            .buckets()
            .filter { it.name().startsWith(Constants.ObjectStorage.DATA_BUCKET_PREFIX) }
            .mapNotNull { bucket ->
                try {
                    val taggingRequest = GetBucketTaggingRequest.builder().bucket(bucket.name()).build()
                    val hasTag =
                        s3Client.getBucketTagging(taggingRequest).tagSet().any {
                            it.key() == Constants.Vpc.LEGACY_TAG_KEY && it.value() == Constants.Vpc.TAG_VALUE
                        }
                    if (hasTag) bucket.name() else null
                } catch (e: S3Exception) {
                    log.debug { "Could not get tags for bucket ${bucket.name()}: ${e.message}" }
                    null
                }
            }

    override fun deleteEmptyBucket(bucketName: String): Result<Unit> =
        try {
            s3Client.deleteBucket(DeleteBucketRequest.builder().bucket(bucketName).build())
            log.info { "Deleted S3 bucket: $bucketName" }
            Result.success(Unit)
        } catch (e: S3Exception) {
            log.warn { "Could not delete bucket $bucketName: ${e.message}" }
            Result.failure(e)
        }

    private companion object {
        private val log = KotlinLogging.logger {}
        private const val NO_SUCH_TAG_SET = "NoSuchTagSet"
        private val BUCKET_NAME = Regex("^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$")

        fun requireValidBucketName(bucketName: String) {
            require(bucketName.matches(BUCKET_NAME)) {
                "Invalid S3 bucket name: $bucketName. Must be lowercase, 3-63 chars, alphanumeric and hyphens only."
            }
        }
    }
}
