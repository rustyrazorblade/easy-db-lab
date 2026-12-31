package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.Constants
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Bucket
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.DeleteBucketMetricsConfigurationRequest
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest
import software.amazon.awssdk.services.s3.model.GetBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.GetBucketTaggingResponse
import software.amazon.awssdk.services.s3.model.ListBucketsResponse
import software.amazon.awssdk.services.s3.model.PutBucketMetricsConfigurationRequest
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.Tag

/** The decisions [S3BucketAdminClient] makes over the S3 client's answers. */
class S3BucketAdminClientTest {
    private val s3 = mock<S3Client>()
    private val admin = S3BucketAdminClient(s3, { "123456789012" })

    private fun s3Error(
        status: Int,
        code: String,
        message: String = code,
    ): S3Exception =
        S3Exception
            .builder()
            .statusCode(status)
            .message(message)
            .awsErrorDetails(
                AwsErrorDetails
                    .builder()
                    .errorCode(code)
                    .errorMessage(message)
                    .build(),
            ).build() as S3Exception

    private fun tags(vararg pairs: Pair<String, String>): GetBucketTaggingResponse =
        GetBucketTaggingResponse
            .builder()
            .tagSet(
                pairs.map { (k, v) ->
                    Tag
                        .builder()
                        .key(k)
                        .value(v)
                        .build()
                },
            ).build()

    @Test
    fun `an invalid bucket name is refused before any S3 call`() {
        assertThatThrownBy { admin.createBucket("Not_A_Bucket") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { admin.tagBucket("", mapOf("a" to "b")) }.isInstanceOf(IllegalArgumentException::class.java)
        verifyNoInteractions(s3)
    }

    @Test
    fun `a bucket this account already owns counts as created`() {
        whenever(s3.createBucket(any<CreateBucketRequest>())).thenThrow(BucketAlreadyOwnedByYouException.builder().message("owned").build())

        assertThat(admin.createBucket("easy-db-lab-owned")).isEqualTo("easy-db-lab-owned")
    }

    @Test
    fun `a bucket with no tag set reads as no tags, and any other failure is rethrown`() {
        whenever(s3.getBucketTagging(any<GetBucketTaggingRequest>()))
            .thenThrow(s3Error(404, "NoSuchTagSet"))
            .thenThrow(s3Error(403, "AccessDenied"))

        assertThat(admin.bucketTags("easy-db-lab-a")).isEmpty()
        assertThatThrownBy { admin.bucketTags("easy-db-lab-a") }.isInstanceOf(S3Exception::class.java)
    }

    @Test
    fun `the bucket policy names the account's roles and the bucket`() {
        admin.putBucketPolicy("easy-db-lab-p")

        val request = argumentCaptor<PutBucketPolicyRequest>().also { verify(s3).putBucketPolicy(it.capture()) }.firstValue
        assertThat(request.bucket()).isEqualTo("easy-db-lab-p")
        assertThat(request.policy()).contains("arn:aws:iam::123456789012:role/").contains("arn:aws:s3:::easy-db-lab-p")
    }

    @Test
    fun `a refused policy whose principal is not visible yet says to re-run setup`() {
        whenever(
            s3.putBucketPolicy(any<PutBucketPolicyRequest>()),
        ).thenThrow(s3Error(403, "MalformedPolicy", "Invalid principal in policy"))

        assertThatThrownBy { admin.putBucketPolicy("easy-db-lab-p") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("re-run profile setup")
    }

    @Test
    fun `request metrics filter by the prefix, and a missing configuration counts as disabled`() {
        whenever(
            s3.deleteBucketMetricsConfiguration(any<DeleteBucketMetricsConfigurationRequest>()),
        ).thenThrow(s3Error(404, "NoSuchConfiguration"))

        admin.enableBucketRequestMetrics("easy-db-lab-m", "clusters/a/", "edl")
        admin.disableBucketRequestMetrics("easy-db-lab-m", "edl")

        val request =
            argumentCaptor<PutBucketMetricsConfigurationRequest>()
                .also { verify(s3).putBucketMetricsConfiguration(it.capture()) }
                .firstValue
        assertThat(request.metricsConfiguration().filter().prefix()).isEqualTo("clusters/a/")
    }

    @Test
    fun `data buckets are the prefixed ones with the marker tag`() {
        val prefix = Constants.ObjectStorage.DATA_BUCKET_PREFIX
        val names = listOf("${prefix}marked", "${prefix}unmarked", "${prefix}unreadable", "other-marked")
        whenever(
            s3.listBuckets(),
        ).thenReturn(ListBucketsResponse.builder().buckets(names.map { Bucket.builder().name(it).build() }).build())
        val marker = Constants.Vpc.LEGACY_TAG_KEY to Constants.Vpc.TAG_VALUE
        whenever(s3.getBucketTagging(any<GetBucketTaggingRequest>())).thenAnswer { call ->
            when (call.getArgument<GetBucketTaggingRequest>(0).bucket()) {
                "${prefix}unmarked" -> tags("other" to "x")
                "${prefix}unreadable" -> throw s3Error(403, "AccessDenied")
                else -> tags(marker)
            }
        }

        assertThat(admin.findDataBuckets()).containsExactly("${prefix}marked")
    }

    @Test
    fun `a bucket S3 will not delete is a failure, not a throw`() {
        whenever(s3.deleteBucket(any<DeleteBucketRequest>())).thenThrow(s3Error(409, "BucketNotEmpty"))

        assertThat(admin.deleteEmptyBucket("easy-db-lab-full").isFailure).isTrue()
    }
}
