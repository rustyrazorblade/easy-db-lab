package com.rustyrazorblade.easydblab.providers.aws

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.sts.StsClient

/**
 * [S3BucketOwnership]: what a HeadBucket answer says about the bucket, and the owner S3 is told to
 * expect. Another account's bucket answers 403 only when the request names the expected owner.
 */
class S3BucketOwnershipTest {
    private val s3: S3Client = mock()
    private val identity: AccountIdentity = mock<AccountIdentity>().also { whenever(it.getAccountId()).thenReturn(ACCOUNT) }
    private val ownership = S3BucketOwnership(s3, identity)

    /**
     * A success is owned; a 403 (another account or no permission) is denied and a 404 is missing.
     *
     * Control: report every failure as not owned; the 500 test stops throwing.
     */
    @ParameterizedTest(name = "HeadBucket answers {0}")
    @CsvSource("200,OWNED", "403,DENIED", "404,MISSING")
    fun `the HeadBucket answer decides ownership`(
        status: Int,
        expected: BucketAnswer,
    ) {
        if (status != 200) whenever(s3.headBucket(any<HeadBucketRequest>())).thenThrow(S3Exception.builder().statusCode(status).build())

        assertThat(ownership.answer("some-bucket")).isEqualTo(expected)
    }

    @Test
    fun `a failure that is not an answer about the bucket is rethrown`() {
        whenever(s3.headBucket(any<HeadBucketRequest>())).thenThrow(S3Exception.builder().statusCode(500).build())

        assertThatThrownBy { ownership.answer("some-bucket") }.isInstanceOf(S3Exception::class.java)
    }

    /**
     * The request names the caller's account as the expected owner, so S3 itself refuses a bucket that
     * another account owns, even one it made readable to this caller.
     *
     * Control: drop `expectedBucketOwner` from the request; the captured owner is null.
     */
    @Test
    fun `the request names the caller's account as the expected owner`() {
        ownership.answer("some-bucket")

        val request = argumentCaptor<HeadBucketRequest>()
        verify(s3).headBucket(request.capture())
        assertThat(request.firstValue.bucket()).isEqualTo("some-bucket")
        assertThat(request.firstValue.expectedBucketOwner()).isEqualTo(ACCOUNT)
    }

    /**
     * Closing the check closes the S3 client and the client behind the account identity, even when
     * the first close fails.
     *
     * Control: drop the `finally`; the identity client stays open when the S3 close throws.
     */
    @Test
    fun `closing the check closes both clients`() {
        var identityClosed = false
        val closing = S3BucketOwnership(s3, identity) { identityClosed = true }
        whenever(s3.close()).thenThrow(IllegalStateException("closed"))

        assertThatThrownBy { closing.close() }.isInstanceOf(IllegalStateException::class.java)

        assertThat(identityClosed).isTrue()
    }

    /**
     * When the S3 client cannot be built, the STS client is closed, a failure of that close is attached
     * to the build failure as suppressed, and the build failure stays the error.
     *
     * Control: drop the `stsClient.close()` call; the verify fails and the suppressed list is empty.
     */
    @Test
    fun `a failed S3 build closes the STS client and keeps the build failure`() {
        val sts: StsClient = mock()
        val closeFailure = IllegalStateException("close failed")
        whenever(sts.close()).thenThrow(closeFailure)
        val buildFailure = IllegalArgumentException("no S3")

        assertThatThrownBy { bucketOwnership(sts) { throw buildFailure } }
            .isSameAs(buildFailure)
            .hasSuppressedException(closeFailure)

        verify(sts).close()
    }

    private companion object {
        const val ACCOUNT = "111122223333"
    }
}
