package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksDestination
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksLocation
import com.rustyrazorblade.easydblab.configuration.eks.awsEksProfileSerializers
import com.rustyrazorblade.easydblab.configuration.profile.DestinationSetup
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.SetupPrompts
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin
import com.rustyrazorblade.easydblab.services.aws.AwsCredentialSetup
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.mock
import java.io.File

/**
 * The EKS destination part of profile setup, over a real credential setup and profile store, with
 * STS and S3 replaced by fakes that record what the flow asked of them.
 */
class AwsEksProfileSetupFlowTest {
    @TempDir
    lateinit var dir: File

    private val eventBus = EventBus()
    private val admin = InMemoryBucketAdmin()

    /** The AWS CLI profiles STS accepts. */
    private val accepted = mutableSetOf(NEW_CLI_PROFILE)

    private val store by lazy { ProfileStore(File(dir, "profile"), awsEksProfileSerializers, SetupBridgeDoubles.NoEarlierProfile) }

    private val context by lazy {
        Context(
            easyDbLabUserDirectory = File(dir, "user"),
            workingDirectory = File(dir, "workspace").absoluteFile,
        )
    }

    private val factory =
        object : AWSClientFactory by mock<AWSClientFactory>() {
            override fun createAccountIdentityWithProfile(
                profileName: String,
                region: String,
            ): AccountIdentity =
                object : AccountIdentity {
                    override fun getAccountId(): String = "000000000000"

                    override fun checkPermissions() = check(profileName in accepted) { "STS rejects $profileName" }
                }

            override fun createBucketAdmin(
                credentials: AwsCredentials,
                region: String,
                accountId: String,
            ): S3BucketAdmin = admin
        }

    private fun run(
        prompter: TestPrompter,
        email: String = EMAIL,
    ) {
        val credentialSetup = AwsCredentialSetup(prompter, SetupPrompts(prompter, eventBus), factory, eventBus) { emptyList() }
        AwsEksProfileSetupFlow(credentialSetup, factory, store, eventBus, context).run(DestinationSetup(email, store.loadForSetup()))
    }

    private fun newProfilePrompter() = TestPrompter(mapOf(PROFILE_QUESTION to NEW_CLI_PROFILE))

    private fun saveProfile(
        bucket: String,
        cliProfile: String = NEW_CLI_PROFILE,
        email: String = EMAIL,
    ) {
        store.replace(Profile(email, AwsEksDestination(AwsEksLocation(REGION), AwsCredentials.AwsProfile(cliProfile), bucket)))
    }

    private fun saved(): AwsEksDestination = store.load().destination as AwsEksDestination

    @Test
    fun `a new profile asks the region, the credentials and the policy offer, and nothing else`() {
        val prompter = newProfilePrompter()

        run(prompter)

        assertThat(prompter.getCallLog().map { it.question }).containsExactly(REGION_QUESTION, PROFILE_QUESTION, POLICY_QUESTION)
        assertThat(store.load()).isEqualTo(
            Profile(EMAIL, AwsEksDestination(AwsEksLocation(REGION), AwsCredentials.AwsProfile(NEW_CLI_PROFILE), admin.created.single())),
        )
    }

    @Test
    fun `the new account bucket gets the marker and Owner tags and no bucket policy`() {
        run(newProfilePrompter())

        val bucket = admin.created.single()
        assertThat(admin.tags.getValue(bucket))
            .containsAllEntriesOf(Constants.Vpc.MARKER_TAGS)
            .containsEntry(AwsConstants.S3.OWNER_TAG_KEY, EMAIL)
        assertThat(admin.calls).noneMatch { it.startsWith("putBucketPolicy") }
    }

    @Test
    fun `the profile is saved with the email and a blank bucket before the bucket is created`() {
        var atCreate: Profile? = null
        admin.onCreate = { atCreate = store.load() }

        run(newProfilePrompter())

        assertThat(atCreate?.email).isEqualTo(EMAIL)
        assertThat((atCreate?.destination as AwsEksDestination).accountBucket).isEmpty()
    }

    @Test
    fun `a saved profile whose credentials STS accepts asks nothing`() {
        saveProfile(bucket = "existing-bucket")
        val prompter = TestPrompter()

        run(prompter)

        assertThat(prompter.getCallLog()).isEmpty()
        assertThat(admin.created).isEmpty()
    }

    @Test
    fun `a saved profile whose credentials STS rejects asks for them again and saves the new ones`() {
        saveProfile(bucket = "existing-bucket", cliProfile = "expired")
        val prompter = newProfilePrompter()

        run(prompter)

        assertThat(prompter.getCallLog().map { it.question }).containsExactly(PROFILE_QUESTION, POLICY_QUESTION)
        assertThat(saved().credentials).isEqualTo(AwsCredentials.AwsProfile(NEW_CLI_PROFILE))
    }

    @Test
    fun `a saved profile with a blank bucket gets one, and no tag call names a blank bucket`() {
        saveProfile(bucket = "")

        run(TestPrompter())

        assertThat(saved().accountBucket).isEqualTo(admin.created.single())
        assertThat(admin.calls).noneMatch { it.endsWith(" ") }
    }

    @Test
    fun `a saved bucket is re-tagged with the current email as its owner`() {
        saveProfile(bucket = "existing-bucket", email = "old@example.test")
        admin.tags["existing-bucket"] = mapOf(AwsConstants.S3.OWNER_TAG_KEY to "old@example.test", "kept" to "yes")

        run(TestPrompter(), email = EMAIL)

        assertThat(admin.tags.getValue("existing-bucket"))
            .containsEntry(AwsConstants.S3.OWNER_TAG_KEY, EMAIL)
            .containsEntry("kept", "yes")
    }

    /** S3 in memory: the buckets made, their tags, and every call as `<operation> <bucket>`. */
    private class InMemoryBucketAdmin : S3BucketAdmin {
        val created = mutableListOf<String>()
        val tags = mutableMapOf<String, Map<String, String>>()
        val calls = mutableListOf<String>()
        var onCreate: () -> Unit = {}

        override fun bucketTags(bucketName: String): Map<String, String> {
            calls += "bucketTags $bucketName"
            return tags[bucketName].orEmpty()
        }

        override fun createBucket(bucketName: String): String {
            calls += "createBucket $bucketName"
            onCreate()
            created += bucketName
            return bucketName
        }

        override fun putBucketPolicy(bucketName: String) {
            calls += "putBucketPolicy $bucketName"
        }

        override fun tagBucket(
            bucketName: String,
            tags: Map<String, String>,
        ) {
            calls += "tagBucket $bucketName"
            this.tags[bucketName] = tags
        }

        override fun enableBucketRequestMetrics(
            bucketName: String,
            prefix: String?,
            configId: String,
        ) = error("not used by setup")

        override fun disableBucketRequestMetrics(
            bucketName: String,
            configId: String,
        ) = error("not used by setup")

        override fun findDataBuckets(): List<String> = error("not used by setup")

        override fun deleteEmptyBucket(bucketName: String): Result<Unit> = error("not used by setup")
    }

    private companion object {
        const val EMAIL = "owner@example.test"
        const val REGION = "us-west-2"
        const val NEW_CLI_PROFILE = "eks-test"
        const val REGION_QUESTION = "What AWS region do you use?"
        const val PROFILE_QUESTION = "AWS Profile name (or press Enter to enter credentials manually)"
        const val POLICY_QUESTION =
            "Print the IAM policies easy-db-lab needs (to request access from an AWS admin)? " +
                "Not required if setup completes — view anytime with 'show-iam-policies'"
    }
}
