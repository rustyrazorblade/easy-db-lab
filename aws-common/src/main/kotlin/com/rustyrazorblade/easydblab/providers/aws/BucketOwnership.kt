package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.Constants
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.S3Exception

/**
 * Whether an S3 bucket belongs to the account behind a set of credentials. Profile setup asks it with
 * the credentials it has just validated, so `--overwrite` keeps a saved account bucket only for the
 * same account. It is separate from the clients the running command holds, which read the saved
 * profile and so carry the profile being replaced. It holds its own clients, so a caller closes it
 * when the check is done.
 */
interface BucketOwnership : AutoCloseable {
    /**
     * True when [bucketName] exists and belongs to the account of these credentials. A bucket of another
     * account and a bucket that is gone are both false.
     *
     * @throws RuntimeException for any other failure (an S3 error status, an STS failure, a network
     *   error); it is not an answer about the bucket
     */
    fun ownsBucket(bucketName: String): Boolean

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

    override fun ownsBucket(bucketName: String): Boolean =
        try {
            s3Client.headBucket(
                HeadBucketRequest
                    .builder()
                    .bucket(bucketName)
                    .expectedBucketOwner(accountIdentity.getAccountId())
                    .build(),
            )
            true
        } catch (e: S3Exception) {
            if (e.statusCode() != Constants.HttpStatus.FORBIDDEN && e.statusCode() != Constants.HttpStatus.NOT_FOUND) throw e
            false
        }
}
