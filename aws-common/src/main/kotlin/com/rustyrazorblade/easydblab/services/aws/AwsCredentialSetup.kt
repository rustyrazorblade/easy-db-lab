package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.configuration.Policy
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsSetupPrompts
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.output.SetupPrompts
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity

/**
 * The AWS access a profile already holds, each value null when it holds none: setup uses a value
 * it is given instead of asking for it, until a check rejects it.
 */
data class SavedAwsAccess(
    val region: String? = null,
    val awsProfile: String? = null,
    val accessKey: String? = null,
    val secret: String? = null,
) {
    /** These values without the credentials, after a credential check rejected them. */
    fun withoutCredentials(): SavedAwsAccess = copy(awsProfile = null, accessKey = null, secret = null)
}

/** The region and credentials that passed the STS check, and the account they belong to. */
data class ValidatedAwsAccess(
    val region: String,
    val credentials: AwsCredentials,
    val accountId: String,
)

/** Setup gave up: the region or the credentials were rejected on the last attempt. */
class AwsCredentialsRejectedException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * The AWS access part of profile setup that every AWS target shares: it asks for the region and
 * the credentials, checks them with STS, and offers to print the IAM policies the target needs.
 *
 * A rejected region or rejected credentials are asked for again, up to [MAX_CREDENTIAL_RETRIES]
 * attempts in all; a rejected value is never reused from [SavedAwsAccess].
 *
 * @param policies the IAM policies to print for an account ID, which differ per target
 */
class AwsCredentialSetup(
    private val prompter: Prompter,
    prompts: SetupPrompts,
    private val awsClientFactory: AWSClientFactory,
    private val eventBus: EventBus,
    private val policies: (accountId: String) -> List<Policy>,
) {
    companion object {
        /** Maximum number of credential validation attempts before giving up. */
        const val MAX_CREDENTIAL_RETRIES = 3
    }

    private val awsPrompts = AwsSetupPrompts(prompter, prompts)

    /**
     * Asks for and checks the region and credentials, starting from [saved].
     *
     * @throws AwsCredentialsRejectedException when the last attempt's region or credentials are rejected
     */
    fun collect(saved: SavedAwsAccess): ValidatedAwsAccess {
        var attempt = 0
        var regionRejected = false
        var credentialsRejected = false
        // Every attempt counts, a rejected region included, so setup asks at most
        // MAX_CREDENTIAL_RETRIES times.
        while (attempt < MAX_CREDENTIAL_RETRIES) {
            attempt++
            // Saved credentials (an AWS profile or a key pair) are used until a credential check
            // fails with them; the retry then asks for them again instead of trying the same ones. A rejected region is
            // asked for again the same way, and leaves the saved profile in use.
            var retryValues = saved
            if (credentialsRejected) retryValues = retryValues.withoutCredentials()
            if (regionRejected) retryValues = retryValues.copy(region = null)
            val region = awsPrompts.region(retryValues.region)
            val credentials = awsPrompts.credentials(retryValues.awsProfile, retryValues.accessKey, retryValues.secret)
            if (!acceptRegion(region, lastAttempt = attempt >= MAX_CREDENTIAL_RETRIES)) {
                // Stays set: a later credentials retry must not read the rejected saved region again.
                regionRejected = true
                continue
            }

            try {
                val accountId = validate(credentials, region)
                return ValidatedAwsAccess(region, credentials, accountId)
            } catch (e: AwsCredentialsRejectedException) {
                if (attempt >= MAX_CREDENTIAL_RETRIES) {
                    throw e
                }
                credentialsRejected = true
                eventBus.emit(Event.Setup.CredentialValidationRetry(attempt, MAX_CREDENTIAL_RETRIES))
            }
        }
        // This shouldn't be reached, but satisfies the compiler
        throw AwsCredentialsRejectedException("Maximum credential validation attempts exceeded")
    }

    /**
     * Checks a saved profile's [credentials] in [region] with STS and asks nothing. Returns null when
     * the region is unknown or STS rejects them; the caller then asks again with [collect].
     */
    fun recheck(
        region: String,
        credentials: AwsCredentials,
    ): ValidatedAwsAccess? {
        if (!AWSClientFactory.isKnownRegion(region)) return null
        eventBus.emit(Event.Setup.ValidatingCredentials)
        val access =
            runCatchingException {
                accountIdentity(credentials, region).use { identity ->
                    identity.checkPermissions()
                    ValidatedAwsAccess(region, credentials, identity.getAccountId())
                }
            }.getOrNull()
        eventBus.emit(if (access != null) Event.Setup.CredentialsValidSuccess else Event.Setup.CredentialsValidFailed)
        return access
    }

    /**
     * Whether [region] is one the SDK knows. An unknown region is reported, and the caller asks for
     * it again; on the [lastAttempt] it fails setup instead.
     */
    private fun acceptRegion(
        region: String,
        lastAttempt: Boolean,
    ): Boolean {
        if (AWSClientFactory.isKnownRegion(region)) return true
        eventBus.emit(Event.Setup.UnknownRegion(region))
        if (lastAttempt) throw AwsCredentialsRejectedException("Unknown AWS region: '$region'")
        return false
    }

    /** Checks [credentials] with STS, offers the IAM policies, and returns the account ID. */
    private fun validate(
        credentials: AwsCredentials,
        region: String,
    ): String {
        eventBus.emit(Event.Setup.ValidatingCredentials)

        // Any failure of the check is reported as a rejection: the user's answer to it is the same.
        return runCatchingException {
            // The identity was built for this check and holds its own STS client, so it is closed after.
            accountIdentity(credentials, region).use { identity ->
                identity.checkPermissions()

                eventBus.emit(Event.Setup.CredentialsValidSuccess)

                offerIamPolicyDisplay(identity)
                identity.getAccountId()
            }
        }.getOrElse { e ->
            eventBus.emit(Event.Setup.CredentialsValidFailed)
            throw AwsCredentialsRejectedException("AWS credentials are invalid", e)
        }
    }

    private fun accountIdentity(
        credentials: AwsCredentials,
        region: String,
    ): AccountIdentity =
        when (credentials) {
            is AwsCredentials.AwsProfile -> awsClientFactory.createAccountIdentityWithProfile(credentials.name, region)
            is AwsCredentials.AccessKey ->
                awsClientFactory.createAccountIdentity(credentials.accessKeyId, credentials.secretAccessKey, region)
        }

    private fun offerIamPolicyDisplay(identity: AccountIdentity) {
        val showPolicies =
            prompter.prompt(
                "Print the IAM policies easy-db-lab needs (to request access from an AWS admin)? " +
                    "Not required if setup completes — view anytime with 'show-iam-policies'",
                "N",
            )
        if (showPolicies.equals("y", true)) {
            eventBus.emit(Event.Setup.IamPoliciesHeader)
            policies(identity.getAccountId()).forEachIndexed { index, policy ->
                eventBus.emit(Event.Setup.IamPolicyDisplay(index, policy.name, policy.body))
            }
            eventBus.emit(Event.Setup.IamPoliciesFooter)
        }
    }
}
