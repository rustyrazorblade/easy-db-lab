package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.LocalStackAws
import com.rustyrazorblade.easydblab.LocalStackS3
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.commands.BuildImage
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.StartupInputs
import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestinationAccess
import com.rustyrazorblade.easydblab.configuration.profile.aws.aws
import com.rustyrazorblade.easydblab.di.contextModule
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.aws.AMIValidationException
import com.rustyrazorblade.easydblab.services.aws.AMIValidator
import com.rustyrazorblade.easydblab.services.aws.AWSResourceSetupService
import com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

/**
 * Integration tests for SetupProfile using LocalStack.
 *
 * These tests verify actual AWS operations (S3 bucket creation, key pair creation) against
 * LocalStack, with the real [ProfileStore] over the test profile directory, so what setup created
 * is asserted on the decoded `profile.yaml`.
 *
 * Uses the JVM-wide [SharedLocalStack] container. Bucket names are made unique per test so
 * co-tenant S3 tests in the same container cannot interfere.
 *
 * LocalStack IAM support is limited, so [LocalStackAws.awsModule] binds a mock IAM client.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SetupProfileIntegrationTest : BaseKoinTest() {
    private lateinit var mockAwsResourceSetup: AWSResourceSetupService
    private lateinit var mockAwsInfra: AwsInfrastructureService
    private lateinit var mockAmiValidator: AMIValidator
    private lateinit var mockCommandExecutor: CommandExecutor
    private lateinit var testPrompter: TestPrompter
    private lateinit var bufferedOutput: BufferedOutputHandler

    @BeforeEach
    fun setupMocks() {
        mockAwsResourceSetup = mock()
        mockAwsInfra = mock()
        mockAmiValidator = mock()
        mockCommandExecutor = mock()
        bufferedOutput = BufferedOutputHandler()
        // A first run with a named AWS profile; LocalStack accepts any credentials.
        testPrompter =
            TestPrompter(
                mapOf(
                    "email" to "user@example.com",
                    "region" to SharedLocalStack.region(),
                    "AWS Profile" to "localstack",
                    "IAM policies" to "N",
                    "Press Enter" to "",
                ),
            )
    }

    override fun additionalTestModules(): List<Module> =
        listOf(
            LocalStackAws.awsModule(),
            module {
                single<AWSResourceSetupService> { mockAwsResourceSetup }
                single<AwsInfrastructureService> { mockAwsInfra }
                single<AMIValidator> { mockAmiValidator }
                single<CommandExecutor> { mockCommandExecutor }
                single<Prompter> { testPrompter }
                single<OutputHandler> { bufferedOutput }
            },
        )

    private val store: ProfileStore get() = getKoin().get()

    /** No profile file of either kind: a first run of setup. */
    private fun noProfile() {
        store.file.delete()
        store.legacyFile.delete()
    }

    /**
     * The bucket setup creates is saved, through the bucket service, into `profile.yaml`.
     *
     * Control: skip the profile update in the bucket service's create path; the decoded bucket is blank.
     */
    @Test
    fun `setup writes the account bucket it created to profile yaml`() {
        noProfile()

        SetupProfile().execute()

        val bucket = store.load().aws.accountBucket
        assertThat(bucket).startsWith("easy-db-lab-")
        assertThat(LocalStackS3.bucketExists(bucket)).isTrue()
    }

    /**
     * The key pair setup creates is saved, through the key pair service, into `profile.yaml`.
     *
     * Control: skip the profile update in the key pair service's generate; the decoded key name is blank.
     */
    @Test
    fun `setup writes the key pair it created to profile yaml`() {
        noProfile()

        SetupProfile().execute()

        val keyName = store.load().aws.keyName
        assertThat(keyName).startsWith("easy-db-lab-")
        assertThat(LocalStackAws.keyPairNames(keyName)).containsExactly(keyName)
        assertThat(store.sshKeyPath).isNotBlank()
    }

    /**
     * The image build at the end of a first setup reads the bucket and key setup created earlier in
     * the same run, through an accessor resolved before either existed.
     *
     * Control: bind AwsDestinationAccess as a snapshot of the profile taken when it is resolved; the
     * recorded build sees a blank bucket and key.
     */
    @Test
    fun `the image build of a new profile sees the bucket and key setup created in the same run`() {
        noProfile()
        // Resolved before setup runs, as the build's own collaborators are in the tool.
        val destination = getKoin().get<AwsDestinationAccess>()
        val seen = mutableListOf<AwsDestination>()
        whenever(mockAmiValidator.validateAMI(any(), any(), anyOrNull()))
            .thenThrow(AMIValidationException.NoAMIFound("easy-db-lab*", Arch.AMD64))
        whenever(mockCommandExecutor.execute<BuildImage>(any())).thenAnswer {
            seen.add(destination.current())
            0
        }

        SetupProfile().execute()

        val saved = store.load().aws
        assertThat(saved.accountBucket).isNotBlank()
        assertThat(saved.keyName).isNotBlank()
        assertThat(seen).hasSize(1)
        assertThat(seen.single().accountBucket).isEqualTo(saved.accountBucket)
        assertThat(seen.single().keyName).isEqualTo(saved.keyName)
    }

    /**
     * `profile setup --name lab` resolves through the same calls `Main` makes: the argument read,
     * the startup resolution over the process's inputs, and the context module over its result. The
     * account default stays what it was.
     *
     * Control: let `SetupProfile` write the account default; `default-profile` then names `lab`.
     */
    @Test
    fun `setup --name lab creates the lab profile and leaves default-profile unchanged`() {
        val userDir = File(tempDir, "user")
        val inputs =
            StartupInputs(
                ProcessEnvironment(mapOf(Constants.Environment.USER_DIR to userDir.path)),
                File(tempDir, "ws").apply { mkdirs() },
                File(tempDir, "home"),
            )
        AccountDefaultProfile(userDir).write("default")
        val arguments = arrayOf("profile", "setup", "--name", "lab")
        val ready =
            SetupProfileOptions.startupProfile(arguments, inputs) as? StartupProfile.Ready
                ?: error("profile setup --name lab did not resolve")
        getKoin().loadModules(listOf(contextModule(ready)), allowOverride = true)

        SetupProfile().apply { options.name = SetupProfileOptions.nameIn(arguments) }.execute()

        assertThat(getKoin().get<Context>().activeProfile).isEqualTo(ActiveProfile("lab", ProfileSource.COMMAND_OPTION))
        assertThat(store.profileDir).isEqualTo(File(userDir, "profiles/lab"))
        assertThat(store.load().aws.accountBucket).startsWith("easy-db-lab-")
        assertThat(AccountDefaultProfile(userDir).read()).isEqualTo(StoredProfileName.Found("default"))
    }
}
