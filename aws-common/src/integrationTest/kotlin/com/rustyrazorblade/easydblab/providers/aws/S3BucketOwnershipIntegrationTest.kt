package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.SharedLocalStack
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.sts.StsClient

/**
 * [S3BucketOwnership] against LocalStack's S3 and STS: a real HeadBucket that names the expected
 * owner, so a request field the SDK rejects or a status the adapter does not map shows here, not
 * only in a stubbed client.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S3BucketOwnershipIntegrationTest {
    private lateinit var s3: S3Client
    private lateinit var sts: StsClient
    private lateinit var ownership: S3BucketOwnership

    @BeforeAll
    fun setUp() {
        s3 = LocalStackClients.s3Client()
        sts = LocalStackClients.stsClient()
        ownership = S3BucketOwnership(s3, StsAccountIdentity(sts))
        SharedLocalStack.createBucket(BUCKET)
    }

    @AfterAll
    fun tearDown() {
        ownership.close()
        sts.close()
    }

    /** Control: report a missing bucket as owned; the second assertion fails. */
    @Test
    fun `a bucket of the caller's account is owned and a missing bucket is not`() {
        assertThat(ownership.answer(BUCKET)).isEqualTo(BucketAnswer.OWNED)
        assertThat(ownership.answer("$BUCKET-missing")).isEqualTo(BucketAnswer.MISSING)
    }

    private companion object {
        const val BUCKET = "bucket-ownership-test-bucket"
    }
}
