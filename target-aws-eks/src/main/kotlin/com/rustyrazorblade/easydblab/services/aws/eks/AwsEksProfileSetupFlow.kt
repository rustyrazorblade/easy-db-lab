package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksDestination
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksLocation
import com.rustyrazorblade.easydblab.configuration.profile.DestinationSetup
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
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
        if (saved == null) newProfile(setup.email) else savedProfile(setup.email, saved)
    }

    private fun newProfile(email: String) {
        val access = credentialSetup.collect(SavedAwsAccess())
        profileStore.replace(Profile(email, AwsEksDestination(AwsEksLocation(access.region), access.credentials)))
        eventBus.emit(Event.Setup.CredentialsSaved)
        createBucket(access, email)
    }

    private fun savedProfile(
        email: String,
        saved: AwsEksDestination,
    ) {
        val region = saved.location.region
        val access = credentialSetup.recheck(region, saved.credentials) ?: credentialSetup.collect(SavedAwsAccess(region = region))
        if (access.region != region || access.credentials != saved.credentials) {
            saveDestination { it.copy(location = AwsEksLocation(access.region), credentials = access.credentials) }
            eventBus.emit(Event.Setup.CredentialsSaved)
        }
        if (saved.accountBucket.isBlank()) {
            createBucket(access, email)
        } else {
            bucketCreator(access) { it.retag(saved.accountBucket, context.profile, email) }
        }
    }

    private fun createBucket(
        access: ValidatedAwsAccess,
        email: String,
    ) {
        eventBus.emit(Event.Setup.S3BucketCreating)
        val bucket = bucketCreator(access) { it.create(context.profile, email) }
        saveDestination { it.copy(accountBucket = bucket) }
        eventBus.emit(Event.Setup.S3BucketCreated(bucket))
    }

    /** Runs [action] on an account bucket creator over an S3 client for [access], closed after. */
    private fun <T> bucketCreator(
        access: ValidatedAwsAccess,
        action: (AccountBucketCreator) -> T,
    ): T = awsClientFactory.createBucketAdmin(access.credentials, access.region, access.accountId).use { action(AccountBucketCreator(it)) }

    private fun saveDestination(change: (AwsEksDestination) -> AwsEksDestination) {
        profileStore.update { profile -> profile.copy(destination = change(profile.destination as AwsEksDestination)) }
    }
}
