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
import com.rustyrazorblade.easydblab.ssh.Response
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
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

    /**
     * `cassandra` is reserved only for kit-ref targets and kit install; cleanup still clears its data.
     * It empties the directory and its `logs` directory without deleting either, and gives both the
     * cassandra owner, because the cassandra user cannot fix them under the root-owned data mount.
     * Only the exact reserved name does this.
     */
    @ParameterizedTest
    @CsvSource(
        "cassandra, sudo mkdir -p /mnt/db1/cassandra/logs && " +
            "sudo find /mnt/db1/cassandra -mindepth 1 -maxdepth 1 ! -name logs -exec rm -rf {} + && " +
            "sudo find /mnt/db1/cassandra/logs -mindepth 1 -delete && " +
            "sudo chown cassandra:cassandra /mnt/db1/cassandra /mnt/db1/cassandra/logs && " +
            "sudo chmod 755 /mnt/db1/cassandra /mnt/db1/cassandra/logs",
        "Cassandra, sudo rm -rf /mnt/db1/Cassandra",
        "cassandra-flight, sudo rm -rf /mnt/db1/cassandra-flight",
        "opensearch, sudo rm -rf /mnt/db1/opensearch",
    )
    fun cleanupRemakesOnlyTheCassandraDirectory(
        kit: String,
        expected: String,
    ) {
        seed(stateWith(ServerType.Database to listOf(dbNode0, dbNode1)))
        val commandCaptor = argumentCaptor<String>()

        runCleanup(kit = kit)

        verify(
            mockRemoteOps,
            times(2),
        ).executeRemotely(org.mockito.kotlin.any(), commandCaptor.capture(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
        assertThat(commandCaptor.allValues).containsOnly(expected)
    }

    /**
     * The otel-collector holds `/mnt/db1/cassandra/logs` as a hostPath mount, so cleanup must never
     * delete it or its parent: every step that deletes reaches only below them (`-mindepth 1`), and
     * both directories end owned by the cassandra user.
     */
    @Test
    fun cassandraCleanupKeepsTheDirectoryAndItsLogsDirectory() {
        seed(stateWith(ServerType.Database to listOf(dbNode0)))
        val commandCaptor = argumentCaptor<String>()
        val dataPath = "${Constants.K8s.DB_MOUNT_PATH}/cassandra"
        val logsPath = "$dataPath/${Constants.Cassandra.LOGS_DIR_NAME}"

        runCleanup(kit = "cassandra")

        verify(
            mockRemoteOps,
        ).executeRemotely(org.mockito.kotlin.any(), commandCaptor.capture(), org.mockito.kotlin.any(), org.mockito.kotlin.any())
        val steps = commandCaptor.firstValue.split(" && ")
        val deletes = steps.filter { it.contains("rm ") || it.contains("-delete") }
        assertThat(deletes).isNotEmpty().allSatisfy { assertThat(it).contains("-mindepth 1") }
        assertThat(steps).doesNotContain("sudo rm -rf $dataPath", "sudo rm -rf $logsPath")
        assertThat(steps).contains(
            "sudo chown ${Constants.Cassandra.DATA_DIR_OWNER} $dataPath $logsPath",
            "sudo chmod ${Constants.Cassandra.DATA_DIR_MODE} $dataPath $logsPath",
        )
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
