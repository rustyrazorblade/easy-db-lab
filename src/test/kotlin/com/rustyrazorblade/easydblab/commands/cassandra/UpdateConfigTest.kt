package com.rustyrazorblade.easydblab.commands.cassandra

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Version
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.ssh.Response
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.nio.file.Path

class UpdateConfigTest : BaseKoinTest() {
    private lateinit var mockClusterStateManager: ClusterStateManager
    private lateinit var mockRemoteOps: RemoteOperationsService
    private lateinit var hostOperationsService: HostOperationsService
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
                single { hostOperationsService }
                single<RemoteOperationsService> { mock<RemoteOperationsService>().also { mockRemoteOps = it } }
                single<CommandExecutor> {
                    object : CommandExecutor {
                        override fun <T : PicoCommand> execute(commandFactory: () -> T): Int {
                            commandFactory()
                            return restartExitCode
                        }

                        override fun <T : PicoCommand> schedule(commandFactory: () -> T) = Unit
                    }
                }
            },
        )

    /** The exit code the executor gives the nested restart. */
    private var restartExitCode = 0

    @BeforeEach
    fun setupMocks() {
        mockClusterStateManager = mock()
        hostOperationsService = HostOperationsService(mockClusterStateManager)
        mockRemoteOps = getKoin().get()
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler

        whenever(mockClusterStateManager.load()).thenReturn(testClusterState)
        whenever(mockRemoteOps.executeRemotely(any<Host>(), any(), any(), any())).doReturn(Response(""))
        whenever(mockRemoteOps.executeRemotely(any<Host>(), argThat { contains("patch-config") }, any(), any()))
            .doReturn(Response("Successfully patched cassandra.yaml"))
        whenever(mockRemoteOps.executeRemotely(any<Host>(), argThat { contains("mktemp") }, any(), any()))
            .doReturn(Response("/tmp/easydblab.12345"))
        whenever(mockRemoteOps.getRemoteVersion(any(), any()))
            .doReturn(Version("/usr/local/cassandra/5.0"))

        // The version's config directory, which download-config creates in the workspace.
        File(context.workingDirectory, "5.0").mkdirs()

        // Create required patch file
        File(context.workingDirectory, "cassandra.patch.yaml").writeText(
            """
            cluster_name: test-cluster
            num_tokens: 4
            """.trimIndent(),
        )
    }

    @AfterEach
    fun cleanup() {
        File(context.workingDirectory, "cassandra.patch.yaml").delete()
    }

    @Test
    fun `execute uploads config to cassandra hosts`() {
        val command = UpdateConfig()
        command.execute()

        val output = outputHandler.messages.joinToString("\n")
        assertThat(output).contains("Uploading cassandra.patch.yaml")
    }

    /** patch-config's output is the only place its warnings show, so it runs with its output printed under the host. */
    @Test
    fun `patch-config runs with its output shown, not hidden`() {
        UpdateConfig().execute()

        verify(mockRemoteOps).executeRemotely(any<Host>(), argThat { contains("patch-config") }, eq(true), eq(false))
    }

    /**
     * A host on a build that has no config directory in the workspace used to be patched first and
     * then fail with a bare "Local directory does not exist". It now fails before touching the
     * host, and names the command that creates the directory.
     */
    @Test
    fun `a missing config directory fails before the host is patched and names download-config`() {
        File(context.workingDirectory, "5.0").deleteRecursively()
        whenever(mockRemoteOps.getRemoteVersion(any(), any()))
            .doReturn(Version("/usr/local/cassandra/5.0.9-custom"))

        assertThatThrownBy { UpdateConfig().execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContainingAll("5.0.9-custom", "download-config --hosts db0")
        verify(mockRemoteOps, never()).executeRemotely(any<Host>(), argThat { contains("patch-config") }, any(), any())
    }

    @Test
    fun `a host filter that matches no node fails instead of succeeding silently`() {
        assertThatThrownBy { UpdateConfig().apply { hosts.hostList = "db9" }.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("db9")
    }

    /** On a multi-host run no host is changed unless every targeted host's directory is there. */
    @Test
    fun `one host without a config directory stops the whole run before any host is patched`() {
        val second = testCassandraHost.copy(alias = "db1", privateIp = "10.0.1.2", instanceId = "i-db1")
        whenever(mockClusterStateManager.load()).thenReturn(
            testClusterState.copy(hosts = mapOf(ServerType.Database to listOf(testCassandraHost, second))),
        )
        whenever(mockRemoteOps.getRemoteVersion(eq(second.toHost()), any()))
            .doReturn(Version("/usr/local/cassandra/5.0.9-custom"))

        assertThatThrownBy { UpdateConfig().execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContainingAll("5.0.9-custom", "db1", "download-config --hosts db1")
        verify(mockRemoteOps, never()).executeRemotely(any<Host>(), argThat { contains("patch-config") }, any(), any())
    }

    /** Hosts are named by alias, as an operator knows them, never as the internal Host object. */
    @Test
    fun `progress output names each host by its alias`() {
        UpdateConfig().execute()

        val output = outputHandler.messages.joinToString("\n")
        assertThat(output).contains(
            "Uploading cassandra.patch.yaml to db0",
            "Patching db0",
            "Created temporary directory /tmp/easydblab.12345 on db0",
            "Configuration updated for db0",
        )
        assertThat(output).doesNotContain("Host(", "i-db0", "54.1.2.3")
    }

    @Test
    fun `a failed restart fails update-config`() {
        restartExitCode = Constants.ExitCodes.ERROR
        val command = UpdateConfig()
        command.restart = true

        assertThatThrownBy { command.execute() }.isInstanceOf(CommandFailedException::class.java)
    }

    @Test
    fun `a restart that succeeds leaves update-config successful`() {
        val command = UpdateConfig()
        command.restart = true

        command.execute()
    }

    /** The node gets the conf directory download-config made in the workspace, never a same-named one in the cwd. */
    @Test
    fun `the version conf directory is uploaded from the workspace`() {
        UpdateConfig().execute()

        val localDir = argumentCaptor<File>()
        verify(mockRemoteOps).uploadDirectory(any(), localDir.capture(), eq("/tmp/easydblab.12345"))
        assertThat(localDir.firstValue).isEqualTo(File(context.workingDirectory, "5.0"))
    }

    /** A path the user types is read as typed, not re-rooted under the workspace; the node always gets it under the fixed patch name. */
    @Test
    fun `a typed patch path is read as typed and uploaded under the fixed remote name`() {
        File(context.workingDirectory, "cassandra.patch.yaml").delete()
        // A name the remote shell would split or run: it must never reach the patch-config command.
        val typed =
            File(tempDir, "elsewhere/big heap;rm.yaml").apply {
                parentFile.mkdirs()
                writeText("num_tokens: 16\n")
            }
        val remote = Constants.ConfigPaths.CASSANDRA_PATCH_FILE
        val uploaded = argumentCaptor<Path>()
        whenever(mockRemoteOps.upload(any(), uploaded.capture(), eq(remote), any())).then {
            assertThat(uploaded.lastValue.toFile().readText()).contains("num_tokens: 16", "listen_address: \"10.0.1.1\"")
        }

        UpdateConfig().apply { file = typed.absolutePath }.execute()

        verify(mockRemoteOps).upload(any(), any(), eq(remote), any())
        verify(mockRemoteOps).executeRemotely(any<Host>(), eq("/usr/local/bin/patch-config $remote"), any(), any())
    }

    /**
     * Golden: patching Cassandra 5.0.6's own `cassandra_latest.yaml` changes only the three address
     * keys. Read back by an independent parser, every other key keeps its position, its value and
     * its type (an integer stays an integer, `"false"` stays a string), and the keys the file leaves
     * empty stay present as null. The patch stays block YAML, one top-level key per line, because
     * the operator reads it on the node.
     */
    @Test
    fun `patching cassandra_latest yaml keeps every key, value type and null`() {
        val sample = checkNotNull(javaClass.getResource("cassandra_latest.yaml")).readText()
        File(context.workingDirectory, "cassandra.patch.yaml").writeText(sample)
        val uploaded = argumentCaptor<Path>()
        var uploadedText = ""
        whenever(mockRemoteOps.upload(any(), uploaded.capture(), any(), any())).then {
            uploadedText = uploaded.lastValue.toFile().readText()
        }

        UpdateConfig().execute()

        val original = parseYamlMap(sample)
        val expected =
            original + listOf("listen_address", "rpc_address", "broadcast_rpc_address").associateWith { "10.0.1.1" }
        val patched = parseYamlMap(uploadedText)
        assertThat(patched).isEqualTo(expected)
        assertThat(patched.keys.toList()).isEqualTo(expected.keys.toList())
        assertThat(patched)
            .containsEntry("prepared_statements_cache_size", null)
            .containsEntry("counter_cache_size", null)
        val topLevelKeyLines = uploadedText.lines().mapNotNull { TOP_LEVEL_KEY.find(it)?.groupValues?.get(1) }
        assertThat(topLevelKeyLines).isEqualTo(expected.keys.toList())
    }

    private fun parseYamlMap(text: String): Map<String, Any?> {
        val parsed: Any? = Yaml().load(text)
        assertThat(parsed).isInstanceOf(Map::class.java)
        return (parsed as Map<*, *>).entries.associate { (key, value) -> key.toString() to value }
    }

    /** A node whose current link resolves to nothing would make the workspace itself its conf dir. */
    @Test
    fun `a host that reports no active version fails before any host is patched`() {
        whenever(mockRemoteOps.getRemoteVersion(any(), any())).doReturn(Version(""))

        assertThatThrownBy { UpdateConfig().execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContainingAll("db0", "no active version")
        verify(mockRemoteOps, never()).uploadDirectory(any(), any(), any())
    }

    private companion object {
        /** A block-style top-level key line: no indent, the key, then a colon. */
        val TOP_LEVEL_KEY = Regex("^([A-Za-z_][A-Za-z0-9_]*):")
    }
}
