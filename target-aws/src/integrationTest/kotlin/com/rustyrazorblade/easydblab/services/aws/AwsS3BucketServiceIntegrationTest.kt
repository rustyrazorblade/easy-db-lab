package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.LocalStackS3
import com.rustyrazorblade.easydblab.providers.aws.StsAccountIdentity
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetBucketTaggingRequest

/**
 * The account bucket service and the STS account identity against a real S3 and STS API
 * (LocalStack): bucket creation, its idempotence, tagging, and the permission check setup runs.
 * Bucket names are unique per test, so co-tenant tests in the shared container cannot interfere.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AwsS3BucketServiceIntegrationTest {
    private lateinit var s3Client: S3Client
    private lateinit var identity: StsAccountIdentity
    private lateinit var service: AwsS3BucketService

    @BeforeAll
    fun setup() {
        s3Client = LocalStackClients.s3Client()
        identity = StsAccountIdentity(LocalStackClients.stsClient())
        service = AwsS3BucketService(s3Client, identity)
    }

    private fun name(prefix: String): String = "$prefix-${System.nanoTime()}"

    @Test
    fun `createBucket creates the bucket and returns its name`() {
        val bucket = name("test-integration-bucket")

        assertThat(service.createBucket(bucket)).isEqualTo(bucket)
        assertThat(LocalStackS3.bucketExists(bucket)).isTrue()
        assertThat(LocalStackS3.bucketNames()).contains(bucket)
    }

    @Test
    fun `createBucket on a bucket that already exists returns its name`() {
        val bucket = name("test-idempotent-bucket")
        service.createBucket(bucket)

        assertThat(service.createBucket(bucket)).isEqualTo(bucket)
    }

    @Test
    fun `tagBucket stores every tag on the bucket`() {
        val bucket = name("test-tagged-bucket")
        service.createBucket(bucket)
        val tags = mapOf("Profile" to "test", "Owner" to "test@example.com", "easy_cass_lab" to "1")

        service.tagBucket(bucket, tags)

        val stored =
            s3Client
                .getBucketTagging(GetBucketTaggingRequest.builder().bucket(bucket).build())
                .tagSet()
                .associate { it.key() to it.value() }
        assertThat(stored).containsAllEntriesOf(tags)
    }

    @Test
    fun `checkPermissions passes with valid credentials`() {
        assertThatCode { identity.checkPermissions() }.doesNotThrowAnyException()
    }
}
