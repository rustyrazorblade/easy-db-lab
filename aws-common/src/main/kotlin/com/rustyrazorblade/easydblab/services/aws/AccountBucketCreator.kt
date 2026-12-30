package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin
import java.util.UUID

/**
 * Creates an account bucket: a new `easy-db-lab-<uuid>` bucket with both marker tags, and the
 * profile and `Owner` tags. It puts no bucket policy: the VM target's policy names the VM instance
 * and EMR roles, which an account with only an EKS profile does not have, so S3 would refuse it.
 * The VM caller puts that policy itself.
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
        bucketAdmin.tagBucket(bucketName, accountTags(profileName, ownerEmail))
        return bucketName
    }

    /**
     * Gives the existing [bucketName] the marker tags and the profile and `Owner` tags of
     * [profileName] and [ownerEmail], keeping its other tags. PutBucketTagging replaces the whole
     * set, so the current set is read and written back merged; nothing is written when it holds them.
     */
    fun retag(
        bucketName: String,
        profileName: String,
        ownerEmail: String,
    ) {
        val current = bucketAdmin.bucketTags(bucketName)
        val merged = current + accountTags(profileName, ownerEmail)
        if (merged != current) bucketAdmin.tagBucket(bucketName, merged)
    }

    private fun accountTags(
        profileName: String,
        ownerEmail: String,
    ): Map<String, String> =
        mapOf(
            AwsConstants.S3.PROFILE_TAG_KEY to profileName,
            AwsConstants.S3.OWNER_TAG_KEY to ownerEmail,
        ) + Constants.Vpc.MARKER_TAGS
}
