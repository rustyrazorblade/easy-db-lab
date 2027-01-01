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
import com.rustyrazorblade.easydblab.providers.aws.BucketAnswer
import com.rustyrazorblade.easydblab.providers.aws.BucketOwnership
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin
import com.rustyrazorblade.easydblab.services.aws.AwsCredentialSetup
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
            ): AccountIdentity = identity(profileName)

            override fun createAccountIdentity(
                accessKey: String,
                secret: String,
                region: String,
            ): AccountIdentity = identity(accessKey)

            override fun createBucketAdmin(
                credentials: AwsCredentials,
                region: String,
                accountId: String,
            ): S3BucketAdmin = admin

            override fun createBucketOwnershipWithProfile(
                profileName: String,
                region: String,
            ): BucketOwnership = ownership(profileName)

            override fun createBucketOwnership(
                accessKey: String,
                secret: String,
                region: String,
            ): BucketOwnership = ownership(accessKey)
        }

    private fun identity(principal: String): AccountIdentity =
        object : AccountIdentity {
            override fun getAccountId(): String = "000000000000"

            override fun checkPermissions() = check(principal in accepted) { "STS rejects $principal" }
        }

    private fun ownership(principal: String): BucketOwnership =
        object : BucketOwnership {
            override fun answer(bucketName: String): BucketAnswer {
                check(bucketName !in unreadable) { "S3 failed reading $bucketName" }
                return if (principal in owners[bucketName].orEmpty()) BucketAnswer.OWNED else BucketAnswer.DENIED
            }
        }

    /** The AWS CLI profiles and access key ids whose account owns each bucket. */
    private val owners = mutableMapOf<String, Set<String>>()

    /** The buckets whose ownership read fails. */
    private val unreadable = mutableSetOf<String>()

    private fun run(
        prompter: TestPrompter,
        email: String = EMAIL,
        overwrite: Boolean = false,
    ) {
        val credentialSetup = AwsCredentialSetup(prompter, SetupPrompts(prompter, eventBus), factory, eventBus) { emptyList() }
        val setup = if (overwrite) DestinationSetup(email, null, store.loadForSetup()) else DestinationSetup(email, store.loadForSetup())
        AwsEksProfileSetupFlow(credentialSetup, factory, store, eventBus, context).run(setup)
    }

    private fun newProfilePrompter() = TestPrompter(mapOf(PROFILE_QUESTION to NEW_CLI_PROFILE))

    private fun saveProfile(
        bucket: String,
        cliProfile: String = NEW_CLI_PROFILE,
        email: String = EMAIL,
        region: String = REGION,
    ) {
        store.replace(Profile(email, AwsEksDestination(AwsEksLocation(region), AwsCredentials.AwsProfile(cliProfile), bucket)))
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
        owners["existing-bucket"] = setOf(NEW_CLI_PROFILE)
        val prompter = TestPrompter()

        run(prompter)

        assertThat(prompter.getCallLog()).isEmpty()
        assertThat(admin.created).isEmpty()
    }

    @Test
    fun `a saved bucket the saved credentials do not own, or that is gone, is replaced by a new one`() {
        saveProfile(bucket = "gone-bucket")

        run(TestPrompter())

        assertThat(saved().accountBucket).isEqualTo(admin.created.single())
        assertThat(admin.calls).noneMatch { it.endsWith(" gone-bucket") }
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
        owners["existing-bucket"] = setOf(NEW_CLI_PROFILE)
        admin.tags["existing-bucket"] = mapOf(AwsConstants.S3.OWNER_TAG_KEY to "old@example.test", "kept" to "yes")

        run(TestPrompter(), email = EMAIL)

        assertThat(admin.tags.getValue("existing-bucket"))
            .containsEntry(AwsConstants.S3.OWNER_TAG_KEY, EMAIL)
            .containsEntry("kept", "yes")
    }

    @Test
    fun `new credentials of the account that owns the saved bucket keep it`() {
        saveProfile(bucket = "existing-bucket", cliProfile = "expired")
        owners["existing-bucket"] = setOf(NEW_CLI_PROFILE)

        run(newProfilePrompter())

        assertThat(saved().accountBucket).isEqualTo("existing-bucket")
        assertThat(admin.created).isEmpty()
    }

    @Test
    fun `new credentials of another account get a new bucket and leave the saved one alone`() {
        saveProfile(bucket = "existing-bucket", cliProfile = "expired")

        run(newProfilePrompter())

        assertThat(saved().accountBucket).isEqualTo(admin.created.single())
        assertThat(admin.calls).noneMatch { it.endsWith(" existing-bucket") }
    }

    @Test
    fun `an overwrite keeps the replaced bucket the new credentials own and re-tags it`() {
        saveProfile(bucket = "old-bucket", email = "old@example.test")
        owners["old-bucket"] = setOf(NEW_CLI_PROFILE)

        run(newProfilePrompter(), overwrite = true)

        assertThat(saved().accountBucket).isEqualTo("old-bucket")
        assertThat(admin.created).isEmpty()
        assertThat(admin.tags.getValue("old-bucket")).containsEntry(AwsConstants.S3.OWNER_TAG_KEY, EMAIL)
    }

    @Test
    fun `saved access keys whose account owns the saved bucket keep it`() {
        val keys = AwsCredentials.AccessKey(ACCESS_KEY_ID, "secret")
        store.replace(Profile(EMAIL, AwsEksDestination(AwsEksLocation(REGION), keys, "key-bucket")))
        accepted += ACCESS_KEY_ID
        owners["key-bucket"] = setOf(ACCESS_KEY_ID)

        run(TestPrompter())

        assertThat(saved().accountBucket).isEqualTo("key-bucket")
        assertThat(admin.created).isEmpty()
    }

    @Test
    fun `an overwrite whose ownership read fails leaves the replaced profile as it was`() {
        saveProfile(bucket = "old-bucket", email = "old@example.test")
        val before = store.load()
        unreadable += "old-bucket"

        assertThatThrownBy { run(newProfilePrompter(), overwrite = true) }.hasMessageContaining("S3 failed reading old-bucket")

        assertThat(store.load()).isEqualTo(before)
        assertThat(admin.created).isEmpty()
    }

    @Test
    fun `an overwrite in another region gets a new bucket`() {
        saveProfile(bucket = "old-bucket", region = "eu-west-1")
        owners["old-bucket"] = setOf(NEW_CLI_PROFILE)

        run(newProfilePrompter(), overwrite = true)

        assertThat(saved().accountBucket).isEqualTo(admin.created.single())
    }

    @Test
    fun `a saved region the SDK does not know is asked again and the saved credentials are kept`() {
        saveProfile(bucket = "existing-bucket", region = "nowhere-1")
        val prompter = TestPrompter()

        run(prompter)

        assertThat(prompter.getCallLog().map { it.question }).contains(REGION_QUESTION).doesNotContain(PROFILE_QUESTION)
        assertThat(saved().location).isEqualTo(AwsEksLocation(REGION))
        assertThat(saved().credentials).isEqualTo(AwsCredentials.AwsProfile(NEW_CLI_PROFILE))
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
        const val ACCESS_KEY_ID = "AKIAEXAMPLEEXAMPLE00"
        const val REGION_QUESTION = "What AWS region do you use?"
        const val PROFILE_QUESTION = "AWS Profile name (or press Enter to enter credentials manually)"
        const val POLICY_QUESTION =
            "Print the IAM policies easy-db-lab needs (to request access from an AWS admin)? " +
                "Not required if setup completes — view anytime with 'show-iam-policies'"
    }
}
