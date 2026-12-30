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

/**
 * [S3BucketOwnership]: what a HeadBucket answer says about the bucket, and the owner S3 is told to
 * expect. Another account's bucket answers 403 only when the request names the expected owner.
 */
class S3BucketOwnershipTest {
    private val s3: S3Client = mock()
    private val identity: AccountIdentity = mock<AccountIdentity>().also { whenever(it.getAccountId()).thenReturn(ACCOUNT) }
    private val ownership = S3BucketOwnership(s3, identity)

    /**
     * A success is owned; a 403 (another account) and a 404 (gone) are not.
     *
     * Control: report every failure as not owned; the 500 test stops throwing.
     */
    @ParameterizedTest(name = "HeadBucket answers {0}")
    @CsvSource("200,true", "403,false", "404,false")
    fun `the HeadBucket answer decides ownership`(
        status: Int,
        expected: Boolean,
    ) {
        if (status != 200) whenever(s3.headBucket(any<HeadBucketRequest>())).thenThrow(S3Exception.builder().statusCode(status).build())

        assertThat(ownership.ownsBucket("some-bucket")).isEqualTo(expected)
    }

    @Test
    fun `a failure that is not an answer about the bucket is rethrown`() {
        whenever(s3.headBucket(any<HeadBucketRequest>())).thenThrow(S3Exception.builder().statusCode(500).build())

        assertThatThrownBy { ownership.ownsBucket("some-bucket") }.isInstanceOf(S3Exception::class.java)
    }

    /**
     * The request names the caller's account as the expected owner, so S3 itself refuses a bucket that
     * another account owns, even one it made readable to this caller.
     *
     * Control: drop `expectedBucketOwner` from the request; the captured owner is null.
     */
    @Test
    fun `the request names the caller's account as the expected owner`() {
        ownership.ownsBucket("some-bucket")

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

    private companion object {
        const val ACCOUNT = "111122223333"
    }
}
