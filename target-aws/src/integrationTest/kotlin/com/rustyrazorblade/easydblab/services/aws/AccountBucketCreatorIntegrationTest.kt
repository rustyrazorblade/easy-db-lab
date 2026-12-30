package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.aws.StsAccountIdentity
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.GetBucketTaggingRequest

/**
 * [AccountBucketCreator] over the real S3 bucket adapter on LocalStack: the new bucket has the
 * bucket policy, both marker tags, and the profile and `Owner` tags.
 *
 * It lives in `target-aws` because the [com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin]
 * adapter it runs on, [AwsS3BucketService], is here.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccountBucketCreatorIntegrationTest {
    private lateinit var s3Client: S3Client
    private lateinit var creator: AccountBucketCreator

    @BeforeAll
    fun setup() {
        s3Client = LocalStackClients.s3Client()
        creator = AccountBucketCreator(AwsS3BucketService(s3Client, StsAccountIdentity(LocalStackClients.stsClient())))
    }

    @Test
    fun `the new bucket has the policy, the marker tags, the profile tag and Owner`() {
        val bucket = creator.create("lab-profile", "owner@example.com")

        val tags =
            s3Client
                .getBucketTagging(GetBucketTaggingRequest.builder().bucket(bucket).build())
                .tagSet()
                .associate { it.key() to it.value() }
        val policy = s3Client.getBucketPolicy(GetBucketPolicyRequest.builder().bucket(bucket).build()).policy()

        assertThat(bucket).startsWith("easy-db-lab-")
        assertThat(tags)
            .containsAllEntriesOf(Constants.Vpc.MARKER_TAGS)
            .containsEntry(AwsConstants.S3.PROFILE_TAG_KEY, "lab-profile")
            .containsEntry(AwsConstants.S3.OWNER_TAG_KEY, "owner@example.com")
        assertThat(policy).contains("arn:aws:s3:::$bucket")
    }
}
