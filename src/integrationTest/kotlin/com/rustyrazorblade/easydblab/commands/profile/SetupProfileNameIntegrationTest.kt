package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.CliRun
import com.rustyrazorblade.easydblab.LocalStackAws
import com.rustyrazorblade.easydblab.LocalStackS3
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.StartupInputs
import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.aws.aws
import com.rustyrazorblade.easydblab.di.KoinModules
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.services.ExternalIpService
import com.rustyrazorblade.easydblab.services.aws.AMIValidator
import com.rustyrazorblade.easydblab.services.aws.AWSResourceSetupService
import com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureService
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.mock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/**
 * `profile setup --name lab` through the process path `Main` takes: the startup resolution, then
 * [CliRun] over fresh production graphs, the real command executor and the real setup, with only
 * the AWS clients on LocalStack and the image build, IAM and Packer VPC steps mocked.
 *
 * It owns the global Koin graph, so it does not extend `BaseKoinTest`. A regression that fails a
 * run reaches the parser's `exitProcess` and ends the test worker; the test is still red, and the
 * worker log names the failure.
 */
class SetupProfileNameIntegrationTest {
    @TempDir
    lateinit var tempDir: File

    @AfterEach
    fun stopGraph() {
        stopKoin()
    }

    private val userDir: File get() = File(tempDir, "user")

    private val workspace: File get() = File(tempDir, "ws")

    private fun startup(): StartupProfile.Ready {
        workspace.mkdirs()
        AccountDefaultProfile(userDir).write(Constants.ConfigPaths.BUILT_IN_PROFILE)
        val inputs =
            StartupInputs(
                ProcessEnvironment(mapOf(Constants.Environment.USER_DIR to userDir.path)),
                workspace,
                File(tempDir, "home"),
            )
        return StartupProfile.resolve(inputs) as? StartupProfile.Ready
            ?: error("the startup profile did not resolve")
    }

    private fun overrides() =
        listOf(
            LocalStackAws.awsModule(),
            module {
                single<AWSResourceSetupService> { mock() }
                single<AwsInfrastructureService> { mock() }
                single<AMIValidator> { mock() }
                single<ExternalIpService> {
                    object : ExternalIpService {
                        override fun getExternalIpAddress(): String = "203.0.113.7"
                    }
                }
                single<Prompter> {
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
                single<OutputHandler> { BufferedOutputHandler() }
            },
        )

    /**
     * Controls: tag the new bucket with the built-in profile name in `AwsS3BucketService` (the tag
     * row fails); bind `ProfileStore` over `profiles/default` in the context module (the key and
     * `profiles/default` rows fail); let `SetupProfile` write the account default (the
     * `default-profile` row fails); mark `SetupProfile` `@BindsWorkspace` (the first run binds the
     * directory to `default`, and the second run refuses it); give each run's parser its own copy of
     * the reported set in `CliRun.runOnce` (the broken kit is reported twice); put `mkdirs()` back on
     * `Context.profileDir` (the startup profile's directory exists, so the `defaultDir` row fails). Running the second
     * pass over the startup profile ends in the restart defect check.
     */
    @Test
    fun `setup --name lab sets up lab only, binds nothing and reports a broken kit once`() {
        val ready = startup()
        val brokenKit = File(workspace, "broken-kit").apply { mkdirs() }
        File(brokenKit, Constants.Kit.CONFIG_FILE).writeText("name: [unterminated\n")
        val reportedKitFailures = mutableSetOf<String>()
        val stderr = ByteArrayOutputStream()
        val originalErr = System.err

        System.setErr(PrintStream(stderr, true))
        try {
            CliRun.run(ready) {
                CliRun.runOnce(arrayOf("profile", "setup", "--name", "lab"), it, reportedKitFailures) { run ->
                    KoinModules.getAllModules(run) +
                        overrides()
                }
            }
        } finally {
            System.setErr(originalErr)
        }

        val bucket =
            GlobalContext
                .get()
                .get<ProfileStore>()
                .load()
                .aws.accountBucket
        val labDir = File(userDir, "${Constants.ConfigPaths.PROFILES_DIR}/lab")
        val defaultDir = File(userDir, "${Constants.ConfigPaths.PROFILES_DIR}/${Constants.ConfigPaths.BUILT_IN_PROFILE}")
        assertSoftly { softly ->
            softly.assertThat(LocalStackS3.bucketTags(bucket)).containsEntry(AwsConstants.S3.PROFILE_TAG_KEY, "lab")
            softly.assertThat(File(labDir, Constants.ConfigPaths.PROFILE_SSH_KEY_FILE)).exists()
            softly.assertThat(defaultDir).doesNotExist()
            softly.assertThat(File(defaultDir, Constants.ConfigPaths.PROFILE_FILE)).doesNotExist()
            softly.assertThat(File(defaultDir, Constants.ConfigPaths.PROFILE_SSH_KEY_FILE)).doesNotExist()
            softly
                .assertThat(AccountDefaultProfile(userDir).read())
                .isEqualTo(StoredProfileName.Found(Constants.ConfigPaths.BUILT_IN_PROFILE))
            softly.assertThat(File(workspace, Constants.Workspace.LOCAL_STATE_FILE)).doesNotExist()
            softly
                .assertThat(stderr.toString().lines().filter { it.startsWith("Warning: skipping kit 'broken-kit'") })
                .hasSize(1)
        }
    }
}
