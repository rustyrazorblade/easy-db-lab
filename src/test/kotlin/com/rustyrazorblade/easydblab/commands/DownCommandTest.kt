package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.InfrastructureStatus
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.updateNetwork
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.providers.aws.DiscoveredResources
import com.rustyrazorblade.easydblab.providers.aws.TeardownResult
import com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import picocli.CommandLine
import java.io.ByteArrayInputStream

class DownCommandTest : BaseKoinTest() {
    private lateinit var mockTeardownService: AwsInfrastructureService
    private lateinit var stateManager: ClusterStateManager
    private lateinit var outputHandler: BufferedOutputHandler

    private val testControlHost =
        ClusterHost(
            publicIp = "54.1.2.5",
            privateIp = "10.0.1.3",
            alias = "control0",
            availabilityZone = "us-west-2a",
            instanceId = "i-control0",
        )

    private val testClusterState =
        ClusterState(
            name = "test-cluster",
            s3Bucket = "test-bucket",
            initConfig = InitConfig(target = AwsInitConfig()),
            target = TestProfiles.awsTarget(),
            hosts =
                mapOf(
                    ServerType.Control to listOf(testControlHost),
                ),
        ).apply {
            updateNetwork(
                InfrastructureState(
                    vpcId = "vpc-test123",
                    subnetIds = listOf("subnet-test"),
                    securityGroupId = "sg-test",
                ),
            )
        }

    private val testDiscoveredResources =
        DiscoveredResources(
            vpcId = "vpc-test123",
            vpcName = "test-cluster",
            instanceIds = listOf("i-control0"),
            securityGroupIds = listOf("sg-test"),
            subnetIds = listOf("subnet-test"),
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<AwsInfrastructureService> { mockTeardownService }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockTeardownService = mock()
        stateManager = getKoin().get()
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler

        stateManager.replace(testClusterState)
    }

    @Nested
    inner class CurrentClusterMode {
        @Test
        fun `execute reports error when no cluster state`() {
            context.workspaceFile(CLUSTER_STATE).delete()

            val command = Down()
            command.autoApprove = true
            command.execute()

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("No cluster state found")
        }

        @Test
        fun `execute reports error when no VPC in cluster state`() {
            val stateNoVpc =
                ClusterState(
                    name = "test-cluster",
                )
            stateManager.replace(stateNoVpc)

            val command = Down()
            command.autoApprove = true
            command.execute()

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("No VPC ID")
        }

        @Test
        fun `execute previews resources in dry-run mode`() {
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(true)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))

            val command = Down()
            command.dryRun = true
            command.execute()

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("DRY RUN")
            assertThat(output).contains("vpc-test123")
        }

        @Test
        fun `execute tears down VPC with auto-approve`() {
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(true)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(false)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))

            val command = Down()
            command.autoApprove = true
            command.execute()

            verify(mockTeardownService).teardownVpc("vpc-test123", false)

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("Teardown completed successfully")
        }

        @Test
        fun `execute updates cluster state on successful teardown`() {
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(true)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(false)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))

            val command = Down()
            command.autoApprove = true
            command.execute()

            val saved = stateManager.load()
            assertThat(saved.infrastructureStatus).isEqualTo(InfrastructureStatus.DOWN)
            assertThat(saved.hosts).isEmpty()
            assertThat(saved.target?.infrastructure).isNull()
        }

        @Test
        fun `execute reports no resources when VPC is empty`() {
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(true)))
                .thenReturn(TeardownResult(success = true, resourcesDeleted = emptyList()))

            val command = Down()
            command.autoApprove = true
            command.execute()

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("No resources found")
        }
    }

    @Nested
    inner class SpecificVpcMode {
        @Test
        fun `execute tears down a named VPC by its tags when no state names it`() {
            whenever(mockTeardownService.teardownVpcByTags(eq("vpc-specific"), eq(true)))
                .thenReturn(
                    TeardownResult.success(
                        DiscoveredResources(vpcId = "vpc-specific", instanceIds = listOf("i-1")),
                    ),
                )
            whenever(mockTeardownService.teardownVpcByTags(eq("vpc-specific"), eq(false)))
                .thenReturn(TeardownResult.success(DiscoveredResources(vpcId = "vpc-specific")))

            val command = Down()
            command.vpcId = "vpc-specific"
            command.autoApprove = true
            command.execute()

            verify(mockTeardownService).teardownVpcByTags("vpc-specific", false)
        }

        @Test
        fun `a dry run on a named VPC only previews it by its tags`() {
            whenever(mockTeardownService.teardownVpcByTags(eq("vpc-specific"), eq(true)))
                .thenReturn(
                    TeardownResult.success(
                        DiscoveredResources(vpcId = "vpc-specific", instanceIds = listOf("i-1"), ownsVpc = false),
                    ),
                )

            val command = Down()
            command.vpcId = "vpc-specific"
            command.dryRun = true
            command.execute()

            verify(mockTeardownService, never()).teardownVpcByTags(any(), eq(false))
            assertThat(outputHandler.messages.joinToString("\n")).contains("kept")
        }
    }

    @Nested
    inner class AllTaggedMode {
        @Test
        fun `execute finds and reports tagged VPCs`() {
            val resources =
                listOf(
                    DiscoveredResources(vpcId = "vpc-1", vpcName = "cluster-1"),
                    DiscoveredResources(vpcId = "vpc-2", vpcName = "cluster-2"),
                )
            whenever(mockTeardownService.teardownAllTagged(eq(true), any()))
                .thenReturn(TeardownResult.success(resources))

            val command = Down()
            command.teardownAll = true
            command.dryRun = true
            command.execute()

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("DRY RUN")
            assertThat(output).contains("vpc-1")
            assertThat(output).contains("vpc-2")
        }

        @Test
        fun `execute reports no VPCs found`() {
            whenever(mockTeardownService.teardownAllTagged(eq(true), any()))
                .thenReturn(TeardownResult(success = true, resourcesDeleted = emptyList()))

            val command = Down()
            command.teardownAll = true
            command.autoApprove = true
            command.execute()

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("No tagged VPCs found")
        }
    }

    @Nested
    inner class PackerMode {
        @Test
        fun `execute tears down packer infrastructure`() {
            val packerResources =
                DiscoveredResources(vpcId = "vpc-packer", vpcName = "packer")
            whenever(mockTeardownService.teardownPackerInfrastructure(eq(true)))
                .thenReturn(TeardownResult.success(packerResources))
            whenever(mockTeardownService.teardownPackerInfrastructure(eq(false)))
                .thenReturn(TeardownResult.success(packerResources))

            val command = Down()
            command.teardownPacker = true
            command.autoApprove = true
            command.execute()

            verify(mockTeardownService).teardownPackerInfrastructure(false)
        }

        @Test
        fun `execute reports no packer VPC found`() {
            whenever(mockTeardownService.teardownPackerInfrastructure(eq(true)))
                .thenReturn(TeardownResult(success = true, resourcesDeleted = emptyList()))

            val command = Down()
            command.teardownPacker = true
            command.autoApprove = true
            command.execute()

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("No packer VPC found")
        }
    }

    @Nested
    inner class ErrorHandling {
        @Test
        fun `execute reports errors on failed teardown`() {
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(true)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(false)))
                .thenReturn(TeardownResult.failure(listOf("Failed to delete SG", "Timeout on instance")))

            val command = Down()
            command.autoApprove = true
            command.execute()

            // Teardown failures are errors, so they go to stderr, not the progress output.
            val errorOutput = outputHandler.errors.joinToString("\n") { it.first }
            assertThat(errorOutput).contains("completed with errors")
            assertThat(errorOutput).contains("Failed to delete SG")
            assertThat(errorOutput).contains("Timeout on instance")
            assertThat(outputHandler.messages.joinToString("\n")).doesNotContain("completed with errors")
        }
    }

    /**
     * `down`'s exit status must reflect whether the infrastructure was actually removed, so a
     * script driving it can tell a failed or declined teardown from a successful one.
     */
    @Nested
    inner class ExitCode {
        @Test
        fun `a teardown that completes with errors exits non-zero`() {
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(true)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(false)))
                .thenReturn(TeardownResult.failure(listOf("Failed to delete SG")))

            val exitCode = Down().apply { autoApprove = true }.call()

            assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        }

        @Test
        fun `a teardown the user declines at the prompt exits non-zero`() {
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(true)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))

            val originalIn = System.`in`
            val exitCode =
                try {
                    System.setIn(ByteArrayInputStream("no\n".toByteArray()))
                    Down().call()
                } finally {
                    System.setIn(originalIn)
                }

            assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
            verify(mockTeardownService, never()).teardownVpc("vpc-test123", false)
            assertThat(outputHandler.messages.joinToString("\n")).contains("Teardown cancelled by user")
        }

        @Test
        fun `a successful teardown exits zero`() {
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(true)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))
            whenever(mockTeardownService.teardownVpc(eq("vpc-test123"), eq(false)))
                .thenReturn(TeardownResult.success(testDiscoveredResources))

            val exitCode = Down().apply { autoApprove = true }.call()

            assertThat(exitCode).isEqualTo(0)
        }
    }

    /**
     * `down` never schedules the owner's data for deletion, so the option that set the expiry is gone.
     */
    @Test
    fun `retention-days is an unknown option`() {
        assertThatThrownBy { CommandLine(Down()).parseArgs("--retention-days", "1") }
            .isInstanceOf(CommandLine.UnmatchedArgumentException::class.java)
            .hasMessageContaining("--retention-days")
    }
}
