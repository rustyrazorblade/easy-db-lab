package com.rustyrazorblade.easydblab.commands.cassandra

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.services.CassandraService
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.KitHookExecutor
import com.rustyrazorblade.easydblab.services.SidecarService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException

class StopTest : BaseKoinTest() {
    private lateinit var mockCassandraService: CassandraService

    /** The [CassandraService] the command gets; a test may replace it before the command runs. */
    private lateinit var cassandraService: CassandraService
    private lateinit var mockSidecarService: SidecarService
    private lateinit var mockClusterStateManager: ClusterStateManager
    private lateinit var hostOperationsService: HostOperationsService
    private lateinit var mockKitHookExecutor: KitHookExecutor
    private lateinit var outputHandler: BufferedOutputHandler

    private val testCassandraHost =
        ClusterHost(
            publicIp = "54.1.2.3",
            privateIp = "10.0.1.1",
            alias = "db0",
            availabilityZone = "us-west-2a",
            instanceId = "i-db0",
        )

    private val secondCassandraHost =
        ClusterHost(
            publicIp = "54.1.2.4",
            privateIp = "10.0.1.2",
            alias = "db1",
            availabilityZone = "us-west-2a",
            instanceId = "i-db1",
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
                    ServerType.Database to listOf(testCassandraHost, secondCassandraHost),
                    ServerType.Control to listOf(testControlHost),
                ),
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<CassandraService> { cassandraService }
                single<SidecarService> { mockSidecarService }
                single<ClusterStateManager> { mockClusterStateManager }
                single { hostOperationsService }
                single<KitHookExecutor> { mockKitHookExecutor }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockCassandraService = mock()
        cassandraService = mockCassandraService
        mockSidecarService = mock()
        mockClusterStateManager = mock()
        mockKitHookExecutor = mock()
        hostOperationsService = HostOperationsService(mockClusterStateManager)
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler

        whenever(mockClusterStateManager.load()).thenReturn(testClusterState)
        whenever(mockCassandraService.stop(any())).thenReturn(Result.success(Unit))
        whenever(mockSidecarService.undeploy(any())).thenReturn(Result.success(Unit))
        whenever(mockCassandraService.isRunning(any())).thenReturn(Result.success(true))
    }

    @Test
    fun `execute stops cassandra on all nodes`() {
        val command = Stop()
        command.execute()

        verify(mockCassandraService, times(2)).stop(any())
    }

    @Test
    fun `a stop of some db nodes leaves the sidecar, the running workload and the kit hooks to the nodes still running`() {
        val command = Stop()
        command.hosts.hostList = "db0"
        command.execute()

        verify(mockCassandraService).stop(testCassandraHost.toHost())
        verify(mockCassandraService, never()).stop(secondCassandraHost.toHost())
        verify(mockSidecarService, never()).undeploy(any())
        verify(mockClusterStateManager, never()).removeRunningWorkload(any())
        verify(mockKitHookExecutor, never()).firePostKitStop(any())
        assertThat(outputHandler.messages.joinToString("\n")).contains("cassandra-sidecar keeps running").contains("db1")
    }

    @Test
    fun `a stop that names every db node removes the sidecar, clears the running workload and fires the stop hooks`() {
        val command = Stop()
        command.hosts.hostList = "db0,db1"
        command.execute()

        verify(mockSidecarService).undeploy(testControlHost)
        verify(mockClusterStateManager).removeRunningWorkload("cassandra")
        verify(mockKitHookExecutor).firePostKitStop("cassandra")
    }

    @Test
    fun `a second partial stop that leaves no db node running removes the sidecar and clears the workload`() {
        Stop().apply { hosts.hostList = "db0" }.execute()
        verify(mockSidecarService, never()).undeploy(any())

        // db0 is down since the first stop; this stop takes db1, the last node still running.
        whenever(mockCassandraService.isRunning(testCassandraHost.toHost())).thenReturn(Result.success(false))
        Stop().apply { hosts.hostList = "db1" }.execute()

        verify(mockSidecarService).undeploy(testControlHost)
        verify(mockClusterStateManager).removeRunningWorkload("cassandra")
        verify(mockKitHookExecutor).firePostKitStop("cassandra")
    }

    /**
     * A node the stop did not take, whose probe fails, counts as still running: the stop does not
     * abort, and the sidecar, the running record and the stop hooks stay. The probe is a fake,
     * because Mockito cannot stub a failed Kotlin `Result`.
     */
    @Test
    fun `a failed probe of a node the stop did not take counts as running and does not abort`() {
        cassandraService =
            object : CassandraService by mockCassandraService {
                override fun isRunning(host: Host): Result<Boolean> = Result.failure(IOException("connection timed out"))
            }

        Stop().apply { hosts.hostList = "db0" }.execute()

        verify(mockCassandraService).stop(testCassandraHost.toHost())
        verify(mockSidecarService, never()).undeploy(any())
        verify(mockClusterStateManager, never()).removeRunningWorkload(any())
        verify(mockKitHookExecutor, never()).firePostKitStop(any())
        assertThat(outputHandler.messages).contains("cassandra-sidecar keeps running: db1 still run the database")
    }

    @Test
    fun `execute undeploys sidecar daemonset`() {
        val command = Stop()
        command.execute()

        verify(mockSidecarService).undeploy(any())
    }

    @Test
    fun `execute outputs stopping messages`() {
        val command = Stop()
        command.execute()

        val output = outputHandler.messages.joinToString("\n")
        assertThat(output).contains("Stopping cassandra service")
        assertThat(output).contains("cassandra-sidecar")
    }
}
