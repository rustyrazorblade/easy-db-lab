package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.yaml.snakeyaml.Yaml
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class HostsTest : BaseKoinTest() {
    private lateinit var mockClusterStateManager: ClusterStateManager
    private lateinit var outputHandler: BufferedOutputHandler
    private val stdout = ByteArrayOutputStream()
    private val originalOut = System.out

    private val testCassandraHost =
        ClusterHost(
            publicIp = "54.1.2.3",
            privateIp = "10.0.1.1",
            alias = "db0",
            availabilityZone = "us-west-2a",
            instanceId = "i-db0",
        )

    private val testStressHost =
        ClusterHost(
            publicIp = "54.1.2.4",
            privateIp = "10.0.1.2",
            alias = "app0",
            availabilityZone = "us-west-2a",
            instanceId = "i-app0",
        )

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
            initConfig = InitConfig(target = AwsInitConfig()),
            target = TestProfiles.awsTarget(),
            hosts =
                mapOf(
                    ServerType.Database to listOf(testCassandraHost),
                    ServerType.Stress to listOf(testStressHost),
                    ServerType.Control to listOf(testControlHost),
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
        System.setOut(PrintStream(stdout))
    }

    @AfterEach
    fun restoreStdout() {
        System.setOut(originalOut)
        stdout.reset()
    }

    @Test
    fun `execute outputs message when cluster state does not exist`() {
        whenever(mockClusterStateManager.exists()).thenReturn(false)

        val command = Hosts()
        command.execute()

        val output = outputHandler.messages.joinToString("\n")
        assertThat(output).contains("Cluster state does not exist")
    }

    @Test
    fun `execute with csv flag outputs comma-separated cassandra hosts`() {
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(testClusterState)

        val command = Hosts()
        command.db = true
        command.execute()

        assertThat(stdout.toString()).contains("54.1.2.3")
    }

    /**
     * The YAML lists every node under its group with its fields, and leaves stdout open: writing
     * through the mapper to `System.out` used to close it, so nothing printed after `hosts` showed.
     */
    @Test
    fun `execute without csv flag prints every node as yaml and leaves stdout open`() {
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(testClusterState)

        Hosts().execute()
        println("after hosts")

        val printed = stdout.toString()
        assertThat(printed).endsWith("after hosts" + System.lineSeparator())
        val parsed = Yaml().load<Map<String, List<Map<String, Any?>>>>(printed.substringBefore("after hosts"))
        assertThat(parsed).containsOnlyKeys("db", "app", "control")
        assertThat(parsed.getValue("db")).containsExactly(
            mapOf(
                "public" to "54.1.2.3",
                "private" to "10.0.1.1",
                "alias" to "db0",
                "availabilityZone" to "us-west-2a",
                "instanceId" to "i-db0",
            ),
        )
        assertThat(parsed.getValue("app").map { it["alias"] }).containsExactly("app0")
        assertThat(parsed.getValue("control").map { it["alias"] }).containsExactly("control0")
    }
}
