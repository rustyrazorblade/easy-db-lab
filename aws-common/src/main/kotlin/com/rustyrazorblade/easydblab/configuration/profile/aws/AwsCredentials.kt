package com.rustyrazorblade.easydblab.configuration.profile.aws

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How the tool authenticates to AWS: a named AWS CLI profile, or an access key pair.
 *
 * Sealed because both forms are AWS and live together; the `type` key picks the form.
 */
@Serializable
sealed interface AwsCredentials {
    /** The name of an AWS CLI profile in the operator's own AWS configuration (SSO or static keys). */
    @Serializable
    @SerialName(AwsProfile.TYPE)
    data class AwsProfile(
        val name: String,
    ) : AwsCredentials {
        companion object {
            /** The credential `type` in the profile file. */
            const val TYPE = "aws-profile"
        }
    }

    /** A static access key pair, for operators who have not set up the AWS CLI. */
    @Serializable
    @SerialName(AccessKey.TYPE)
    data class AccessKey(
        val accessKeyId: String,
        val secretAccessKey: String,
    ) : AwsCredentials {
        companion object {
            /** The credential `type` in the profile file. */
            const val TYPE = "access-key"
        }
    }
}

/**
 * How `profile show` names these credentials without their secret: `aws-profile <name>`, with
 * `(not set)` for a blank name, or `access-key`.
 */
val AwsCredentials.shownForm: String
    get() =
        when (this) {
            is AwsCredentials.AwsProfile -> "${AwsCredentials.AwsProfile.TYPE} ${name.ifBlank { "(not set)" }}"
            is AwsCredentials.AccessKey -> AwsCredentials.AccessKey.TYPE
        }
