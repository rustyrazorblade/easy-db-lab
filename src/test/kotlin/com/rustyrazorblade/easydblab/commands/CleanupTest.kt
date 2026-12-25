package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.services.DirectoryModel
import com.rustyrazorblade.easydblab.ssh.Response
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File

class CleanupTest : BaseKoinTest() {
    private lateinit var mockRemoteOps: RemoteOperationsService
    private lateinit var outputHandler: BufferedOutputHandler

    private val controlHost = ClusterHost("54.1.2.3", "10.0.0.1", "control0", "us-west-2a", "i-control")
    private val dbNode0 = ClusterHost("54.2.0.0", "10.0.2.0", "db0", "us-west-2a", "i-db0")
    private val dbNode1 = ClusterHost("54.2.0.1", "10.0.2.1", "db1", "us-west-2b", "i-db1")
    private val appNode0 = ClusterHost("54.3.0.0", "10.0.3.0", "app0", "us-west-2a", "i-app0")

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<RemoteOperationsService> { mock() }
            },
        )

    @BeforeEach
    fun setup() {
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler
        mockRemoteOps = get()
        whenever(
            mockRemoteOps.executeRemotely(
                host = org.mockito.kotlin.any(),
                command = org.mockito.kotlin.any(),
                output = org.mockito.kotlin.any(),
                secret = org.mockito.kotlin.any(),
            ),
        ).thenReturn(Response("", ""))
    }

    private fun stateWith(vararg pairs: Pair<ServerType, List<ClusterHost>>): ClusterState =
        ClusterState(
            name = "test-cluster",
            s3Bucket = "test-bucket",
            initConfig = InitConfig(target = AwsInitConfig(), name = "test-cluster"),
            target = TestProfiles.awsTarget(),
            hosts = mapOf(ServerType.Control to listOf(controlHost)) + pairs.toMap(),
        )

    private fun seed(state: ClusterState) = getKoin().get<ClusterStateManager>().replace(state)

    private fun runCleanup(
        kit: String = "myworkload",
        nodeType: ServerType = ServerType.Database,
    ) {
        val cmd = Cleanup()
        cmd.kit = kit
        cmd.nodeType = nodeType
        cmd.execute()
    }

    // -------------------------------------------------------------------------
    // Input validation
    // -------------------------------------------------------------------------

    @Test
    fun `workload name with path separator is rejected`() {
        seed(stateWith(ServerType.Database to listOf(dbNode0)))
        assertThatThrownBy { runCleanup(kit = "../other") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `workload name with space is rejected`() {
        seed(stateWith(ServerType.Database to listOf(dbNode0)))
        assertThatThrownBy { runCleanup(kit = "my workload") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `workload name starting with dash is rejected`() {
        seed(stateWith(ServerType.Database to listOf(dbNode0)))
        assertThatThrownBy { runCleanup(kit = "-bad") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    // -------------------------------------------------------------------------
    // Node pool targeting
    // -------------------------------------------------------------------------

    @Test
    fun `db node-type issues rm command on db nodes`() {
        seed(
            stateWith(ServerType.Database to listOf(dbNode0, dbNode1)),
        )
        runCleanup(nodeType = ServerType.Database)
        verify(
            mockRemoteOps,
            times(2),
        ).executeRemotely(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `Stress node-type issues rm command on app nodes`() {
        seed(
            stateWith(ServerType.Stress to listOf(appNode0)),
        )
        runCleanup(nodeType = ServerType.Stress)
        verify(
            mockRemoteOps,
            times(1),
        ).executeRemotely(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `no SSH calls made when target node pool is absent`() {
        seed(stateWith())
        runCleanup()
        verify(
            mockRemoteOps,
            times(0),
        ).executeRemotely(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `one SSH call issued per node`() {
        seed(
            stateWith(ServerType.Database to listOf(dbNode0, dbNode1)),
        )
        runCleanup()
        verify(
            mockRemoteOps,
            times(2),
        ).executeRemotely(org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `rm command targets kit-scoped data path`() {
        seed(
            stateWith(ServerType.Database to listOf(dbNode0)),
        )
        val commandCaptor = argumentCaptor<String>()
        runCleanup(kit = "clickhouse")
        verify(
            mockRemoteOps,
        ).executeRemotely(org.mockito.kotlin.any(), commandCaptor.capture(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
        assertThat(commandCaptor.firstValue)
            .isEqualTo("sudo rm -rf ${Constants.K8s.DB_MOUNT_PATH}/clickhouse")
    }

    /** Only the exact reserved name `cassandra` keeps its directory; every other kit's is deleted. */
    @ParameterizedTest
    @CsvSource(
        "Cassandra, sudo rm -rf /mnt/db1/Cassandra",
        "cassandra-flight, sudo rm -rf /mnt/db1/cassandra-flight",
        "opensearch, sudo rm -rf /mnt/db1/opensearch",
    )
    fun cleanupOfAnyOtherKitDeletesItsDirectory(
        kit: String,
        expected: String,
    ) {
        seed(stateWith(ServerType.Database to listOf(dbNode0, dbNode1)))

        assertThat(cleanupCommands(kit)).hasSize(2).containsOnly(expected)
    }

    /**
     * The otel-collector holds `/mnt/db1/cassandra/logs` as a hostPath mount, so cleanup must never
     * delete it or its parent: every step that deletes reaches only below them (`-mindepth 1`).
     */
    @Test
    fun cassandraCleanupKeepsTheDirectoryAndItsLogsDirectory() {
        seed(stateWith(ServerType.Database to listOf(dbNode0)))
        val dataPath = DirectoryModel.CASSANDRA_DATA_PATH
        val logsPath = "$dataPath/${Constants.Cassandra.LOGS_DIR_NAME}"

        val steps = shellSteps(cleanupCommands("cassandra").single())

        val deletes = steps.filter { it.contains("rm ") || it.contains("-delete") }
        assertThat(deletes).isNotEmpty().allSatisfy { assertThat(it).contains("-mindepth 1") }
        assertThat(steps).doesNotContain("sudo rm -rf $dataPath", "sudo rm -rf $logsPath")
    }

    /**
     * After the delete, cleanup leaves the same directories, owners and modes that
     * `setup_instance.sh` makes, so `cassandra start`, the stress tools and the profiler can write
     * where they did before.
     */
    @Test
    fun cassandraCleanupRemakesEveryDirectorySetupInstanceMakes() {
        seed(stateWith(ServerType.Database to listOf(dbNode0)))

        val steps = shellSteps(cleanupCommands("cassandra").single())

        assertThat(DirectoryModel(DirectoryModel.CASSANDRA_DATA_PATH).applyAll(steps).tree)
            .isEqualTo(DirectoryModel.setupInstanceTree())
    }

    /**
     * A delete that fails (a busy file) must not leave the directories owned by root: the restore
     * steps still run, and the script still exits with the delete's status, so the command fails.
     * The script runs in a real shell with a `sudo` stand-in that records each command and fails
     * every `find`.
     */
    @Test
    fun cassandraCleanupRestoresAfterAFailedDeleteAndStillFails(
        @TempDir bin: File,
    ) {
        seed(stateWith(ServerType.Database to listOf(dbNode0)))
        val script = cleanupCommands("cassandra").single()
        val ran = File(bin, "ran.log")
        File(bin, "sudo").apply {
            writeText("#!/bin/sh\necho \"\$*\" >> \"${ran.path}\"\ncase \"\$1\" in find) exit 3 ;; esac\nexit 0\n")
            setExecutable(true)
        }

        val process =
            ProcessBuilder("sh", "-c", script)
                .apply { environment()["PATH"] = "${bin.path}:${System.getenv("PATH")}" }
                .redirectErrorStream(true)
                .start()
        val exit = process.waitFor()

        val restored = DirectoryModel(DirectoryModel.CASSANDRA_DATA_PATH).applyAll(ran.readLines()).tree
        assertThat(exit).isEqualTo(3)
        assertThat(restored).isEqualTo(DirectoryModel.setupInstanceTree())
    }

    /** The commands of a cleanup script, one per entry, with its braces and status bookkeeping dropped. */
    private fun shellSteps(script: String): List<String> =
        script
            .split("&&", ";")
            .map {
                it
                    .trim()
                    .removePrefix("{")
                    .removeSuffix("}")
                    .trim()
            }.filter { it.startsWith("sudo ") }

    private fun cleanupCommands(kit: String): List<String> {
        val commandCaptor = argumentCaptor<String>()
        runCleanup(kit = kit)
        verify(
            mockRemoteOps,
            org.mockito.kotlin.atLeastOnce(),
        ).executeRemotely(org.mockito.kotlin.any(), commandCaptor.capture(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
        return commandCaptor.allValues
    }

    // -------------------------------------------------------------------------
    // Events
    // -------------------------------------------------------------------------

    @Test
    fun `complete event is emitted after all nodes are cleaned`() {
        seed(
            stateWith(ServerType.Database to listOf(dbNode0, dbNode1)),
        )
        runCleanup(kit = "presto")
        assertThat(outputHandler.messages.joinToString("\n")).contains("Cleanup complete for 'presto'")
    }

    @Test
    fun `node cleaned event is emitted per node`() {
        seed(
            stateWith(ServerType.Database to listOf(dbNode0, dbNode1)),
        )
        runCleanup()
        assertThat(outputHandler.messages.filter { it.contains("Cleaned") }).hasSize(2)
    }
}
