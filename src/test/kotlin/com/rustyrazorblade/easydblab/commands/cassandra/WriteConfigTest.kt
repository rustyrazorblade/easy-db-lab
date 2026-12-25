package com.rustyrazorblade.easydblab.commands.cassandra

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.builtInCqlContact
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.nio.file.Files

class WriteConfigTest : BaseKoinTest() {
    private lateinit var mockClusterStateManager: ClusterStateManager
    private lateinit var outputHandler: BufferedOutputHandler

    private val testCassandraHost =
        ClusterHost(
            publicIp = "54.1.2.3",
            privateIp = "10.0.1.1",
            alias = "db0",
            availabilityZone = "us-west-2a",
            instanceId = "i-db0",
        )

    private val testClusterState =
        ClusterState(
            name = "test-cluster",
            initConfig = InitConfig(target = AwsInitConfig()),
            target = TestProfiles.awsTarget(),
            hosts =
                mapOf(
                    ServerType.Database to listOf(testCassandraHost),
                ),
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<ClusterStateManager> { mockClusterStateManager }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockClusterStateManager = mock()
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler

        whenever(mockClusterStateManager.load()).thenReturn(testClusterState)
    }

    @Test
    fun `execute writes config file with cluster name`() {
        val command = WriteConfig()
        command.execute()

        val output = outputHandler.messages.joinToString("\n")
        assertThat(output).contains("Writing new configuration file")

        // Verify the file was written
        val configFile = File(context.workingDirectory, "cassandra.patch.yaml")
        assertThat(configFile).exists()
        val content = configFile.readText()
        assertThat(content).contains("test-cluster")
        assertThat(content).contains("10.0.1.1")
        configFile.delete()
    }

    @Test
    fun `execute uses custom token count`() {
        val command = WriteConfig()
        command.tokens = 8
        command.execute()

        val configFile = File(context.workingDirectory, "cassandra.patch.yaml")
        assertThat(configFile).exists()
        val content = configFile.readText()
        assertThat(content).contains("8")
        configFile.delete()
    }

    /** With no typed path, a workspace patch file that is a link is replaced, never written through. */
    @Test
    fun `the workspace patch file replaces a link with a regular file and keeps the link target`() {
        val owner = File(tempDir, "outside/patch.yaml").apply { parentFile.mkdirs() }
        owner.writeText("owner")
        context.workingDirectory.mkdirs()
        val link = File(context.workingDirectory, "cassandra.patch.yaml").toPath()
        Files.createSymbolicLink(link, owner.toPath())

        WriteConfig().execute()

        assertThat(owner).hasContent("owner")
        assertThat(Files.isSymbolicLink(link)).isFalse()
        assertThat(link.toFile()).content().contains("test-cluster")
    }

    /** The patch holds exactly these keys and value types, so a change of YAML library cannot change it unseen. */
    @Test
    fun `the patch file holds every setting with its type`() {
        WriteConfig().execute()

        val written: Map<String, Any?> = Yaml().load(File(context.workingDirectory, "cassandra.patch.yaml").readText())
        assertThat(written).isEqualTo(
            mapOf(
                "cluster_name" to "test-cluster",
                "num_tokens" to 4,
                "seed_provider" to
                    mapOf(
                        "class_name" to "org.apache.cassandra.locator.SimpleSeedProvider",
                        "parameters" to mapOf("seeds" to "10.0.1.1"),
                    ),
                "hints_directory" to "/mnt/db1/cassandra/hints",
                "data_file_directories" to listOf("/mnt/db1/cassandra/data"),
                "commitlog_directory" to "/mnt/db1/cassandra/commitlog",
                "concurrent_reads" to 64,
                "concurrent_writes" to 64,
                "trickle_fsync" to true,
                "endpoint_snitch" to "Ec2Snitch",
            ),
        )
    }

    /**
     * The reserved `cassandra` target gives the region as the CQL datacenter (`builtInCqlContact`,
     * tested in target-api `BuiltInCassandraTest`). That holds only while the written snitch is
     * `Ec2Snitch`, which names the DC after the region, so a snitch change fails here.
     */
    @Test
    fun `the written snitch is Ec2Snitch, which names the datacenter that the reserved cassandra target gives`() {
        WriteConfig().execute()

        val written: Map<String, Any?> = Yaml().load(File(context.workingDirectory, "cassandra.patch.yaml").readText())
        assertThat(written["endpoint_snitch"]).isEqualTo("Ec2Snitch")
        assertThat(testClusterState.builtInCqlContact()?.datacenter).isEqualTo(testClusterState.region())
    }

    /** A path the user types is written as typed, not re-rooted under the workspace. */
    @Test
    fun `a typed absolute path is written as typed`() {
        val typed = File(tempDir, "elsewhere/patch.yaml").apply { parentFile.mkdirs() }

        WriteConfig().apply { file = typed.absolutePath }.execute()

        assertThat(typed).content().contains("test-cluster")
        assertThat(File(context.workingDirectory, "cassandra.patch.yaml")).doesNotExist()
    }
}
