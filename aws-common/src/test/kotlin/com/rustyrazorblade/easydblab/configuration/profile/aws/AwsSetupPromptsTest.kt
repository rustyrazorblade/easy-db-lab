package com.rustyrazorblade.easydblab.configuration.profile.aws

import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.SetupPrompts
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The AWS setup questions over a scripted prompter, and the form `profile show` gives the credentials. */
class AwsSetupPromptsTest {
    private fun prompts(prompter: TestPrompter) = AwsSetupPrompts(prompter, SetupPrompts(prompter, EventBus()))

    @Test
    fun `a saved region is kept and a missing one is asked with us-west-2 as the default`() {
        val prompter = TestPrompter()

        assertThat(prompts(prompter).region("eu-central-1")).isEqualTo("eu-central-1")
        assertThat(prompter.getCallLog()).isEmpty()

        assertThat(prompts(prompter).region(null)).isEqualTo("us-west-2")
        assertThat(prompter.getCallLog().single().default).isEqualTo("us-west-2")
    }

    /** Control: ask for the profile name even when one is saved; the call log is not empty. */
    @Test
    fun `a saved profile name is used without asking`() {
        val prompter = TestPrompter()

        val credentials = prompts(prompter).credentials("saved-profile", "AKIA", "secret")

        assertThat(credentials).isEqualTo(AwsCredentials.AwsProfile("saved-profile"))
        assertThat(prompter.getCallLog()).isEmpty()
    }

    @Test
    fun `a named profile answer gives profile credentials and asks for no key`() {
        val prompter = TestPrompter(mapOf("AWS Profile name" to "dev"))

        val credentials = prompts(prompter).credentials(null, null, null)

        assertThat(credentials).isEqualTo(AwsCredentials.AwsProfile("dev"))
        assertThat(prompter.wasPromptedFor("Access Key")).isFalse()
    }

    /** Control: drop `secret = true` from the secret question; the secret is asked in the clear. */
    @Test
    fun `a blank profile answer asks for an access key pair and masks the secret`() {
        val prompter = TestPrompter(mapOf("AWS Profile name" to "", "AWS Access Key" to "AKIA", "Secret Access Key" to "s3cr3t"))

        val credentials = prompts(prompter).credentials(" ", null, null)

        assertThat(credentials).isEqualTo(AwsCredentials.AccessKey("AKIA", "s3cr3t"))
        assertThat(prompter.getCallLog().map { it.secret }).containsExactly(false, false, true)
    }

    @Test
    fun `a blank profile answer keeps a saved key pair without asking for it`() {
        val prompter = TestPrompter(mapOf("AWS Profile name" to ""))

        val credentials = prompts(prompter).credentials(null, "AKIA", "s3cr3t")

        assertThat(credentials).isEqualTo(AwsCredentials.AccessKey("AKIA", "s3cr3t"))
        assertThat(prompter.getCallLog()).hasSize(1)
    }

    /** Control: show the secret for an access key; the form is not `access-key`. */
    @Test
    fun `the shown form names the profile, marks a blank name, and never shows a key`() {
        assertThat(AwsCredentials.AwsProfile("dev").shownForm).isEqualTo("aws-profile dev")
        assertThat(AwsCredentials.AwsProfile("").shownForm).isEqualTo("aws-profile (not set)")
        assertThat(AwsCredentials.AccessKey("AKIA", "s3cr3t").shownForm).isEqualTo("access-key")
    }
}
