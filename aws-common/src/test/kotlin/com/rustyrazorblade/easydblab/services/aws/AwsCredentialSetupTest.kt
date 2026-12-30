package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.SetupPrompts
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * [AwsCredentialSetup]'s retry rules: a rejected region or rejected credentials are asked for
 * again and never reused from the saved values, and the third rejection ends setup.
 */
class AwsCredentialSetupTest {
    private val eventBus = EventBus()
    private val factory = mock<AWSClientFactory>()

    /** An identity whose STS check passes with [accountId], or fails when [accountId] is null. */
    private fun identity(accountId: String?): AccountIdentity =
        object : AccountIdentity {
            override fun getAccountId(): String = accountId ?: error("no account")

            override fun checkPermissions() {
                if (accountId == null) error("credentials rejected")
            }
        }

    private fun setup(prompter: TestPrompter): AwsCredentialSetup =
        AwsCredentialSetup(prompter, SetupPrompts(prompter, eventBus), factory, eventBus) { emptyList() }

    private fun TestPrompter.timesAsked(question: String): Int = getCallLog().count { it.question.contains(question) }

    @Test
    fun `a rejected region is asked for again and the saved credentials are kept`() {
        whenever(factory.createAccountIdentityWithProfile(eq("saved-profile"), eq("us-east-2"))).thenReturn(identity("111"))
        val prompter = TestPrompter()
        prompter.addSequentialResponses("AWS region", "us-east-2")

        val access = setup(prompter).collect(SavedAwsAccess(region = "nowhere-1", awsProfile = "saved-profile"))

        assertThat(access).isEqualTo(ValidatedAwsAccess("us-east-2", AwsCredentials.AwsProfile("saved-profile"), "111"))
        assertThat(prompter.timesAsked("AWS region")).isEqualTo(1)
    }

    @Test
    fun `rejected saved credentials are asked for again instead of reused`() {
        whenever(factory.createAccountIdentityWithProfile(eq("saved-profile"), any())).thenReturn(identity(null))
        whenever(factory.createAccountIdentityWithProfile(eq("good-profile"), any())).thenReturn(identity("222"))
        val prompter = TestPrompter(mapOf("AWS Profile" to "good-profile"))

        val access = setup(prompter).collect(SavedAwsAccess(region = "us-west-2", awsProfile = "saved-profile"))

        assertThat(access.credentials).isEqualTo(AwsCredentials.AwsProfile("good-profile"))
        assertThat(access.accountId).isEqualTo("222")
        assertThat(prompter.timesAsked("AWS Profile")).isEqualTo(1)
    }

    @Test
    fun `a recheck STS accepts returns the access and asks nothing`() {
        whenever(factory.createAccountIdentityWithProfile(eq("saved-profile"), eq("us-west-2"))).thenReturn(identity("333"))
        val prompter = TestPrompter()

        val access = setup(prompter).recheck("us-west-2", AwsCredentials.AwsProfile("saved-profile"))

        assertThat(access).isEqualTo(ValidatedAwsAccess("us-west-2", AwsCredentials.AwsProfile("saved-profile"), "333"))
        assertThat(prompter.getCallLog()).isEmpty()
    }

    @Test
    fun `a recheck STS rejects, or of an unknown region, returns nothing`() {
        whenever(factory.createAccountIdentityWithProfile(eq("expired"), any())).thenReturn(identity(null))
        whenever(factory.createAccountIdentityWithProfile(eq("good-profile"), any())).thenReturn(identity("444"))

        assertThat(setup(TestPrompter()).recheck("us-west-2", AwsCredentials.AwsProfile("expired"))).isNull()
        assertThat(setup(TestPrompter()).recheck("nowhere-1", AwsCredentials.AwsProfile("good-profile"))).isNull()
    }

    @Test
    fun `the third rejection ends setup`() {
        whenever(factory.createAccountIdentityWithProfile(any(), any())).thenReturn(identity(null))
        val prompter = TestPrompter(mapOf("AWS Profile" to "bad-profile"))

        assertThatThrownBy { setup(prompter).collect(SavedAwsAccess(region = "us-west-2")) }
            .isInstanceOf(AwsCredentialsRejectedException::class.java)
            .hasMessage("AWS credentials are invalid")
        assertThat(prompter.timesAsked("AWS Profile")).isEqualTo(AwsCredentialSetup.MAX_CREDENTIAL_RETRIES)
    }
}
