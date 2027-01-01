package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.runCatchingException
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.sts.StsClient

/**
 * What S3 says about a bucket for the account behind a set of credentials, with the HTTP status that
 * says it.
 *
 * @property status the S3 status the answer comes from
 */
enum class BucketAnswer(
    val status: Int,
) {
    /** The bucket exists and the account owns it. */
    OWNED(Constants.HttpStatus.OK),

    /** The bucket exists, but the account could not prove it owns it (another owner, or a missing permission). */
    DENIED(Constants.HttpStatus.FORBIDDEN),

    /** The bucket is gone. */
    MISSING(Constants.HttpStatus.NOT_FOUND),
}

/**
 * Whether an S3 bucket belongs to the account behind a set of credentials. Profile setup asks it with
 * the credentials it has just validated, so `--overwrite` keeps a saved account bucket only for the
 * same account. It is separate from the clients the running command holds, which read the saved
 * profile and so carry the profile being replaced. It holds its own clients, so a caller closes it
 * when the check is done.
 */
interface BucketOwnership : AutoCloseable {
    /**
     * What S3 says about [bucketName] for the account of these credentials: owned, denied (another
     * account's bucket, or a missing permission, which S3 answers alike) or missing.
     *
     * @throws RuntimeException for any other failure (an S3 error status, an STS failure, a network
     *   error); it is not an answer about the bucket
     */
    fun answer(bucketName: String): BucketAnswer

    /** Releases the clients the check holds; a check that holds none keeps this default. */
    override fun close() = Unit
}

/**
 * [BucketOwnership] on a HeadBucket call that sets `expectedBucketOwner` to the caller's account ID,
 * so S3 itself refuses (403) a bucket another account owns, even one that account made readable to
 * this caller. [close] closes [s3Client] and [identityClient], the client behind [accountIdentity].
 */
class S3BucketOwnership(
    private val s3Client: S3Client,
    private val accountIdentity: AccountIdentity,
    private val identityClient: AutoCloseable = AutoCloseable { },
) : BucketOwnership {
    override fun close() {
        try {
            s3Client.close()
        } finally {
            identityClient.close()
        }
    }

    override fun answer(bucketName: String): BucketAnswer =
        try {
            s3Client.headBucket(
                HeadBucketRequest
                    .builder()
                    .bucket(bucketName)
                    .expectedBucketOwner(accountIdentity.getAccountId())
                    .build(),
            )
            BucketAnswer.OWNED
        } catch (e: S3Exception) {
            when (e.statusCode()) {
                BucketAnswer.DENIED.status -> BucketAnswer.DENIED
                BucketAnswer.MISSING.status -> BucketAnswer.MISSING
                else -> throw e
            }
        }
}

/**
 * A [BucketOwnership] over [stsClient] and the S3 client [buildS3] makes. When [buildS3] throws, nothing
 * else closes [stsClient], so it is closed here, a close failure is attached to the build failure as
 * suppressed, and the build failure stays the error.
 */
internal fun bucketOwnership(
    stsClient: StsClient,
    buildS3: () -> S3Client,
): BucketOwnership {
    val s3Client =
        runCatchingException(buildS3).getOrElse { buildFailure ->
            runCatchingException { stsClient.close() }.onFailure(buildFailure::addSuppressed)
            throw buildFailure
        }
    return S3BucketOwnership(s3Client, StsAccountIdentity(stsClient), stsClient)
}
