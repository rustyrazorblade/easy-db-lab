package com.rustyrazorblade.easydblab.configuration.profile.aws

import com.rustyrazorblade.easydblab.configuration.profile.SavedSetup
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.AWS_ACCESS_KEY
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.AWS_PROFILE
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.AWS_SECRET
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.AXONOPS_KEY
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.AXONOPS_ORG
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.EMAIL
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.KEY_NAME
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.REGION
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.S3_BUCKET
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.SSH_TRANSPORT
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.TAILSCALE_CLIENT_ID
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.TAILSCALE_CLIENT_SECRET
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader.Companion.TAILSCALE_TAG

/**
 * Maps between the AWS profile's dotted paths in `profile.yaml` and the flat keys of the earlier
 * `settings.yaml`, in both directions.
 *
 * The store converts an earlier file to paths with [setupPaths], so setup reads one shape for both
 * formats. The AWS setup flow, written against the flat keys, reads them back with [setupValues].
 * Neither direction checks a value: setup reports a bad one and asks again.
 */
object AwsSetupPaths {
    private const val CREDENTIALS_TYPE = "destination.credentials.type"
    private const val PROFILE_NAME = "destination.credentials.name"
    private const val ACCESS_KEY_ID = "destination.credentials.accessKeyId"
    private const val SECRET_ACCESS_KEY = "destination.credentials.secretAccessKey"

    /** The access key pair's flat keys and the dotted paths that hold them. */
    private val KEY_PAIR = listOf(AWS_ACCESS_KEY to ACCESS_KEY_ID, AWS_SECRET to SECRET_ACCESS_KEY)

    /** Each flat key and the dotted path that holds it, for every value but the credentials. */
    private val PATHS =
        listOf(
            EMAIL to SavedSetup.EMAIL_PATH,
            REGION to "destination.location.region",
            KEY_NAME to "destination.keyName",
            S3_BUCKET to "destination.accountBucket",
            SSH_TRANSPORT to "destination.sshTransport",
            TAILSCALE_CLIENT_ID to SavedSetup.TAILSCALE_CLIENT_ID_PATH,
            TAILSCALE_CLIENT_SECRET to SavedSetup.TAILSCALE_CLIENT_SECRET_PATH,
            TAILSCALE_TAG to "tailscale.tag",
            AXONOPS_ORG to SavedSetup.AXONOPS_ORG_PATH,
            AXONOPS_KEY to SavedSetup.AXONOPS_KEY_PATH,
        )

    /**
     * The flat setup keys for the dotted [paths]; the credentials follow their `type`. An AWS CLI
     * profile also brings back a key pair that an earlier file held beside it, so setup can reuse it
     * at the key prompts if the user clears the profile name. A `profile.yaml` never holds one there:
     * the store refuses the unknown keys.
     */
    fun setupValues(paths: Map<String, String>): Map<String, String> {
        val credentials =
            when (paths[CREDENTIALS_TYPE]) {
                AwsCredentials.AwsProfile.TYPE -> listOf(AWS_PROFILE to PROFILE_NAME) + KEY_PAIR
                AwsCredentials.AccessKey.TYPE -> KEY_PAIR
                else -> emptyList()
            }
        return (PATHS + credentials).mapNotNull { (key, path) -> paths[path]?.let { key to it } }.toMap()
    }

    /**
     * The dotted paths for the flat [values] of a `settings.yaml`, with the destination type `aws`.
     * The credentials take the form [LegacyAwsProfileReader.migrate] reads: a named AWS CLI profile
     * wins over an access key pair, and either key of the pair is enough to keep the pair, so setup
     * reuses it. A key pair beside a winning profile name is kept too, for the same reuse. A blank
     * profile name with no key pair is kept as a blank profile name.
     */
    fun setupPaths(values: Map<String, String>): Map<String, String> =
        buildMap {
            put(SavedSetup.DESTINATION_TYPE_PATH, AwsDestination.TYPE)
            PATHS.forEach { (key, path) -> values[key]?.let { put(path, it) } }
            putAll(credentialPaths(values))
        }

    private fun credentialPaths(values: Map<String, String>): Map<String, String> {
        val profile = values[AWS_PROFILE]
        val key = values[AWS_ACCESS_KEY]
        val secret = values[AWS_SECRET]
        val pair = listOfNotNull(key?.let { ACCESS_KEY_ID to it }, secret?.let { SECRET_ACCESS_KEY to it }).toMap()
        return when {
            !profile.isNullOrBlank() -> mapOf(CREDENTIALS_TYPE to AwsCredentials.AwsProfile.TYPE, PROFILE_NAME to profile) + pair
            pair.isNotEmpty() -> mapOf(CREDENTIALS_TYPE to AwsCredentials.AccessKey.TYPE) + pair
            profile != null -> mapOf(CREDENTIALS_TYPE to AwsCredentials.AwsProfile.TYPE, PROFILE_NAME to profile)
            else -> emptyMap()
        }
    }
}
