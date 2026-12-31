package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdminClient
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.GetBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.PutBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.Tag
import software.amazon.awssdk.services.s3.model.Tagging

/**
 * [AccountBucketCreator] over the real S3 bucket adapter ([S3BucketAdminClient]) on LocalStack:
 * the new bucket has both marker tags and the profile and `Owner` tags, and no bucket policy, which
 * only the VM target puts; a re-tag adds them and keeps the bucket's other tags.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccountBucketCreatorIntegrationTest {
    private lateinit var s3Client: S3Client
    private lateinit var creator: AccountBucketCreator

    @BeforeAll
    fun setup() {
        s3Client = LocalStackClients.s3Client()
        creator = AccountBucketCreator(S3BucketAdminClient(s3Client, { "000000000000" }))
    }

    /** Control: drop `Owner` from the account tags; the entry assertion fails. */
    @Test
    fun `the new bucket has the marker tags, the profile tag and Owner, and no policy`() {
        val bucket = creator.create("lab-profile", "owner@example.com")

        assertThat(bucket).startsWith("easy-db-lab-")
        assertThat(tags(bucket))
            .containsAllEntriesOf(Constants.Vpc.MARKER_TAGS)
            .containsEntry(AwsConstants.S3.PROFILE_TAG_KEY, "lab-profile")
            .containsEntry(AwsConstants.S3.OWNER_TAG_KEY, "owner@example.com")
        assertThatThrownBy { s3Client.getBucketPolicy(GetBucketPolicyRequest.builder().bucket(bucket).build()) }
            .isInstanceOf(S3Exception::class.java)
    }

    /** Control: write only the account tags in `retag` (no merge); the kept tag is lost. */
    @Test
    fun `a re-tag sets the new Owner and keeps the bucket's other tags`() {
        val bucket = creator.create("lab-profile", "old@example.com")
        s3Client.putBucketTagging(
            PutBucketTaggingRequest
                .builder()
                .bucket(bucket)
                .tagging(
                    Tagging
                        .builder()
                        .tagSet(
                            Tag
                                .builder()
                                .key("kept")
                                .value("yes")
                                .build(),
                        ).build(),
                ).build(),
        )

        creator.retag(bucket, "lab-profile", "new@example.com")

        assertThat(tags(bucket))
            .containsAllEntriesOf(Constants.Vpc.MARKER_TAGS)
            .containsEntry(AwsConstants.S3.OWNER_TAG_KEY, "new@example.com")
            .containsEntry("kept", "yes")
    }

    private fun tags(bucket: String): Map<String, String> =
        s3Client
            .getBucketTagging(GetBucketTaggingRequest.builder().bucket(bucket).build())
            .tagSet()
            .associate { it.key() to it.value() }
}
