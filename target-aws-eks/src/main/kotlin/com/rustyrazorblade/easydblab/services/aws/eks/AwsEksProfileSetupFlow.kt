package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksDestination
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksLocation
import com.rustyrazorblade.easydblab.configuration.profile.DestinationSetup
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedSetup
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.BucketAnswer
import com.rustyrazorblade.easydblab.providers.aws.BucketOwnership
import com.rustyrazorblade.easydblab.services.aws.AccountBucketCreator
import com.rustyrazorblade.easydblab.services.aws.AwsCredentialSetup
import com.rustyrazorblade.easydblab.services.aws.SavedAwsAccess
import com.rustyrazorblade.easydblab.services.aws.ValidatedAwsAccess

/**
 * The AWS EKS destination part of profile setup: the region and credentials, checked with STS, and
 * the account bucket. It asks no email (the shared part's), and no SSH, key pair or AMI question,
 * because an EKS cluster's nodes are not VMs the tool reaches.
 *
 * A new profile is saved with a blank bucket before anything is created, so a failure after the
 * credentials check leaves a profile that a re-run finishes. A saved profile's credentials are
 * re-checked without a question and asked again only after STS rejects them; its bucket is created
 * when blank and otherwise re-tagged with the current owner.
 *
 * A bucket an earlier profile named (the one `--overwrite` replaces, or the saved one after the
 * credentials change) is kept only when the region is the same and the new credentials own it;
 * otherwise the profile gets a new bucket and the old one is left as it is.
 */
class AwsEksProfileSetupFlow(
    private val credentialSetup: AwsCredentialSetup,
    private val awsClientFactory: AWSClientFactory,
    private val profileStore: ProfileStore,
    private val eventBus: EventBus,
    private val context: Context,
) : ProfileSetupFlow {
    override fun run(setup: DestinationSetup) {
        val saved = if (setup.saved?.type == AwsEksDestination.TYPE) profileStore.load().destination as? AwsEksDestination else null
        if (saved == null) newProfile(setup.email, setup.replaced) else savedProfile(setup.email, saved)
    }

    private fun newProfile(
        email: String,
        replaced: SavedSetup?,
    ) {
        val access = credentialSetup.collect(SavedAwsAccess())
        val old = replaced?.takeIf { it.type == AwsEksDestination.TYPE }?.paths.orEmpty()
        // The keep decision comes before the save, so a failure in it leaves the replaced profile as it was.
        val bucket = keptBucket(old[BUCKET_PATH].orEmpty(), old[REGION_PATH], access)
        profileStore.replace(Profile(email, AwsEksDestination(AwsEksLocation(access.region), access.credentials, bucket)))
        eventBus.emit(Event.Setup.CredentialsSaved)
        finishBucket(access, email, bucket)
    }

    private fun savedProfile(
        email: String,
        saved: AwsEksDestination,
    ) {
        val region = saved.location.region
        val access = credentialSetup.recheck(region, saved.credentials) ?: credentialSetup.collect(askAgain(region, saved.credentials))
        val unchanged = access.region == region && access.credentials == saved.credentials
        val bucket = if (unchanged) saved.accountBucket else keptBucket(saved.accountBucket, region, access)
        if (!unchanged) {
            saveDestination { it.copy(location = AwsEksLocation(access.region), credentials = access.credentials, accountBucket = bucket) }
            eventBus.emit(Event.Setup.CredentialsSaved)
        }
        finishBucket(access, email, bucket)
    }

    /**
     * What [collect][AwsCredentialSetup.collect] starts from after the recheck failed. A known region
     * means STS rejected the credentials, so only the region is kept; an unknown one means the
     * credentials were never checked, so they are kept and only the region is asked again.
     */
    private fun askAgain(
        region: String,
        credentials: AwsCredentials,
    ): SavedAwsAccess {
        if (AWSClientFactory.isKnownRegion(region)) return SavedAwsAccess(region = region)
        return when (credentials) {
            is AwsCredentials.AwsProfile -> SavedAwsAccess(awsProfile = credentials.name)
            is AwsCredentials.AccessKey -> SavedAwsAccess(accessKey = credentials.accessKeyId, secret = credentials.secretAccessKey)
        }
    }

    /**
     * [bucket] when it is set, [oldRegion] is the region of [access] and the credentials of [access]
     * own it; otherwise blank, so the profile gets a new bucket.
     */
    private fun keptBucket(
        bucket: String,
        oldRegion: String?,
        access: ValidatedAwsAccess,
    ): String {
        if (bucket.isBlank() || oldRegion != access.region) return ""
        val answer = bucketOwnership(access).use { it.answer(bucket) }
        if (answer != BucketAnswer.OWNED) {
            eventBus.emit(Event.Setup.AccountBucketNotKept(bucket, answer.status))
            return ""
        }
        eventBus.emit(Event.Setup.AccountBucketKept(bucket))
        return bucket
    }

    /** Creates the account bucket when [bucket] is blank, and otherwise re-tags it with the current owner. */
    private fun finishBucket(
        access: ValidatedAwsAccess,
        email: String,
        bucket: String,
    ) {
        if (bucket.isNotBlank()) {
            bucketCreator(access) { it.retag(bucket, context.profile, email) }
            return
        }
        eventBus.emit(Event.Setup.S3BucketCreating)
        val created = bucketCreator(access) { it.create(context.profile, email) }
        saveDestination { it.copy(accountBucket = created) }
        eventBus.emit(Event.Setup.S3BucketCreated(created))
    }

    /** Runs [action] on an account bucket creator over an S3 client for [access], closed after. */
    private fun <T> bucketCreator(
        access: ValidatedAwsAccess,
        action: (AccountBucketCreator) -> T,
    ): T = awsClientFactory.createBucketAdmin(access.credentials, access.region, access.accountId).use { action(AccountBucketCreator(it)) }

    /** The ownership check for the credentials of [access]. */
    private fun bucketOwnership(access: ValidatedAwsAccess): BucketOwnership =
        when (val credentials = access.credentials) {
            is AwsCredentials.AwsProfile -> awsClientFactory.createBucketOwnershipWithProfile(credentials.name, access.region)
            is AwsCredentials.AccessKey ->
                awsClientFactory.createBucketOwnership(credentials.accessKeyId, credentials.secretAccessKey, access.region)
        }

    private fun saveDestination(change: (AwsEksDestination) -> AwsEksDestination) {
        profileStore.update { profile -> profile.copy(destination = change(profile.destination as AwsEksDestination)) }
    }

    private companion object {
        const val REGION_PATH = "destination.location.region"
        const val BUCKET_PATH = "destination.accountBucket"
    }
}
