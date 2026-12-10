package com.rustyrazorblade.easydblab.configuration.profile.aws

import com.rustyrazorblade.easydblab.output.PromptField
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.output.SetupPrompts

/**
 * The AWS questions of profile setup: the region and the credentials.
 *
 * They sit beside [AwsCredentials], which they build, so every AWS target asks them the same way.
 */
class AwsSetupPrompts(
    private val prompter: Prompter,
    private val prompts: SetupPrompts,
) {
    /** The region: [saved] when the profile holds one, else asked, with [DEFAULT_REGION] as the default. */
    fun region(saved: String?): String = prompts.promptIfMissing(saved, PromptField(REGION_QUESTION, DEFAULT_REGION))

    /**
     * The credentials. A non-blank [savedProfile] is used as is. Otherwise the AWS CLI profile is asked
     * first, and a blank answer asks for an access key pair, prefilled from [savedKey] and [savedSecret].
     */
    fun credentials(
        savedProfile: String?,
        savedKey: String?,
        savedSecret: String?,
    ): AwsCredentials {
        val profile = savedProfile?.takeIf { it.isNotBlank() } ?: prompter.prompt(PROFILE_QUESTION, "")
        if (profile.isNotEmpty()) return AwsCredentials.AwsProfile(profile)
        val key = prompts.promptIfMissing(savedKey, PromptField(ACCESS_KEY_QUESTION, ""))
        val secret = prompts.promptIfMissing(savedSecret, PromptField(SECRET_QUESTION, "", secret = true))
        return AwsCredentials.AccessKey(key, secret)
    }

    private companion object {
        const val DEFAULT_REGION = "us-west-2"
        const val REGION_QUESTION = "What AWS region do you use?"
        const val PROFILE_QUESTION = "AWS Profile name (or press Enter to enter credentials manually)"
        const val ACCESS_KEY_QUESTION = "Please enter your AWS Access Key"
        const val SECRET_QUESTION = "Please enter your AWS Secret Access Key"
    }
}
