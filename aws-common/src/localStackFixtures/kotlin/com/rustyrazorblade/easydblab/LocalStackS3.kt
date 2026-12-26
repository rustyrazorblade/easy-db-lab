package com.rustyrazorblade.easydblab

import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.GetBucketLifecycleConfigurationRequest
import software.amazon.awssdk.services.s3.model.GetBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.PutBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.Tag
import software.amazon.awssdk.services.s3.model.Tagging

/**
 * Reads and writes the buckets and objects of the shared [SharedLocalStack] container, for tests
 * that check what the code under test stored. Every helper names only plain values, never an AWS
 * SDK type, so a test outside the AWS module uses them without the SDK.
 */
object LocalStackS3 {
    private const val HTTP_NOT_FOUND = 404
    private val s3 get() = SharedLocalStack.s3

    /** Every key in [bucket] under [prefix], across all pages of the listing. */
    fun listKeys(
        bucket: String,
        prefix: String = "",
    ): List<String> =
        s3
            .listObjectsV2Paginator(
                ListObjectsV2Request
                    .builder()
                    .bucket(bucket)
                    .prefix(prefix)
                    .build(),
            ).contents()
            .map { it.key() }

    /** The bytes of the object at [key] in [bucket]. */
    fun getBytes(
        bucket: String,
        key: String,
    ): ByteArray =
        s3
            .getObjectAsBytes(
                GetObjectRequest
                    .builder()
                    .bucket(bucket)
                    .key(key)
                    .build(),
            ).asByteArray()

    /** Writes [bytes] to [key] in [bucket], replacing any object there. */
    fun putBytes(
        bucket: String,
        key: String,
        bytes: ByteArray,
    ) {
        s3.putObject(
            PutObjectRequest
                .builder()
                .bucket(bucket)
                .key(key)
                .build(),
            RequestBody.fromBytes(bytes),
        )
    }

    /** The content type S3 holds for the object at [key] in [bucket]. */
    fun contentType(
        bucket: String,
        key: String,
    ): String =
        s3
            .headObject(
                HeadObjectRequest
                    .builder()
                    .bucket(bucket)
                    .key(key)
                    .build(),
            ).contentType()

    /**
     * The ids of [bucket]'s lifecycle rules; empty when the bucket has no lifecycle configuration,
     * which S3 reports as `NoSuchLifecycleConfiguration`.
     */
    fun bucketLifecycleRules(bucket: String): List<String> =
        try {
            s3
                .getBucketLifecycleConfiguration(GetBucketLifecycleConfigurationRequest.builder().bucket(bucket).build())
                .rules()
                .map { it.id() ?: "" }
        } catch (e: S3Exception) {
            if (e.awsErrorDetails()?.errorCode() == "NoSuchLifecycleConfiguration") emptyList() else throw e
        }

    /** True when [bucket] exists. */
    fun bucketExists(bucket: String): Boolean =
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build())
            true
        } catch (_: NoSuchBucketException) {
            false
        } catch (e: S3Exception) {
            if (e.statusCode() == HTTP_NOT_FOUND) false else throw e
        }

    /** Every bucket's name. */
    fun bucketNames(): List<String> = s3.listBuckets().buckets().map { it.name() }

    /** [bucket]'s tag set, by key. */
    fun bucketTags(bucket: String): Map<String, String> =
        s3
            .getBucketTagging(GetBucketTaggingRequest.builder().bucket(bucket).build())
            .tagSet()
            .associate { it.key() to it.value() }

    /** Replaces [bucket]'s tag set with [tags]. */
    fun tagBucket(
        bucket: String,
        tags: Map<String, String>,
    ) {
        val tagSet =
            tags.map { (key, value) ->
                Tag
                    .builder()
                    .key(key)
                    .value(value)
                    .build()
            }
        s3.putBucketTagging(
            PutBucketTaggingRequest
                .builder()
                .bucket(bucket)
                .tagging(Tagging.builder().tagSet(tagSet).build())
                .build(),
        )
    }
}
