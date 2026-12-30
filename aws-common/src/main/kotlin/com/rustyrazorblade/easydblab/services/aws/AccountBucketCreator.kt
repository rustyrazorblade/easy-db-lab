package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin
import java.util.UUID

/**
 * Creates an account bucket: a new `easy-db-lab-<uuid>` bucket with the bucket policy, both
 * marker tags, and the profile and `Owner` tags.
 *
 * It reads no profile and saves nothing: the caller passes the profile name and owner email, and
 * records the returned name where its target keeps it.
 */
class AccountBucketCreator(
    private val bucketAdmin: S3BucketAdmin,
) {
    /** Creates the bucket for the profile [profileName], owned by [ownerEmail], and returns its name. */
    fun create(
        profileName: String,
        ownerEmail: String,
    ): String {
        val bucketName = "easy-db-lab-${UUID.randomUUID()}"
        bucketAdmin.createBucket(bucketName)
        bucketAdmin.putBucketPolicy(bucketName)
        bucketAdmin.tagBucket(
            bucketName,
            mapOf(
                AwsConstants.S3.PROFILE_TAG_KEY to profileName,
                AwsConstants.S3.OWNER_TAG_KEY to ownerEmail,
            ) + Constants.Vpc.MARKER_TAGS,
        )
        return bucketName
    }
}
