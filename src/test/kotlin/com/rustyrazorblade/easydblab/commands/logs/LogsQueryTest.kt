package com.rustyrazorblade.easydblab.commands.logs

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.captureStdout
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.services.LokiQueryService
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

class LogsQueryTest : BaseKoinTest() {
    private companion object {
        /** The stream selector every query without `-q` starts with: the current cluster. */
        const val CLUSTER = """{cluster="test-cluster-c1"}"""
    }

    private lateinit var mockLokiQueryService: LokiQueryService
    private lateinit var mockClusterStateManager: ClusterStateManager
    private lateinit var outputHandler: BufferedOutputHandler

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<LokiQueryService> { mockLokiQueryService }
                single<ClusterStateManager> { mockClusterStateManager }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockLokiQueryService = mock()
        mockClusterStateManager = mock()
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler

        // Local-mode cluster by default: the redirect guard passes, so query building runs.
        whenever(mockClusterStateManager.load()).thenReturn(
            ClusterState(
                name = "test-cluster",
                clusterId = "c1",
                initConfig = InitConfig(target = AwsInitConfig()),
                target = TestProfiles.awsTarget(),
            ),
        )
    }

    @Test
    fun `execute refuses on a telemetry-redirect cluster`() {
        whenever(mockClusterStateManager.load()).thenReturn(
            ClusterState(
                name = "test-cluster",
                initConfig =
                    InitConfig(
                        target = AwsInitConfig(),
                        telemetryRedirect = TelemetryRedirect.fromBaseHost("10.0.0.9"),
                    ),
                target = TestProfiles.awsTarget(),
            ),
        )

        val command = LogsQuery()

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("telemetry-redirect")

        verify(mockLokiQueryService, never()).query(any(), any(), any())
    }

    @Nested
    inner class QueryBuilding {
        @Test
        fun `execute queries every line of the current cluster with no filters`() {
            whenever(mockLokiQueryService.query(eq(CLUSTER), any(), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.execute()

            verify(mockLokiQueryService).query(eq(CLUSTER), eq("1h"), eq(100))
        }

        @Test
        fun `execute builds query with source filter`() {
            whenever(mockLokiQueryService.query(eq("""{cluster="test-cluster-c1", service_name="cassandra"}"""), any(), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.source = "cassandra"
            command.execute()

            verify(mockLokiQueryService).query(eq("""{cluster="test-cluster-c1", service_name="cassandra"}"""), any(), any())
        }

        @Test
        fun `execute builds query with host filter`() {
            whenever(mockLokiQueryService.query(eq("""$CLUSTER | host_name="db0""""), any(), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.host = "db0"
            command.execute()

            verify(mockLokiQueryService).query(eq("""$CLUSTER | host_name="db0""""), any(), any())
        }

        @Test
        fun `execute builds query with multiple filters`() {
            val expected = """{cluster="test-cluster-c1", service_name="cassandra"} | host_name="db0""""
            whenever(mockLokiQueryService.query(eq(expected), any(), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.source = "cassandra"
            command.host = "db0"
            command.execute()

            verify(mockLokiQueryService).query(eq(expected), any(), any())
        }

        @Test
        fun `execute builds query with unit filter`() {
            whenever(mockLokiQueryService.query(eq("""$CLUSTER | systemd_unit="docker.service""""), any(), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.unit = "docker.service"
            command.execute()

            verify(mockLokiQueryService).query(eq("""$CLUSTER | systemd_unit="docker.service""""), any(), any())
        }

        @Test
        fun `execute builds query with grep filter`() {
            whenever(mockLokiQueryService.query(eq("""$CLUSTER |= "OutOfMemory""""), any(), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.grep = "OutOfMemory"
            command.execute()

            verify(mockLokiQueryService).query(eq("""$CLUSTER |= "OutOfMemory""""), any(), any())
        }

        @Test
        fun `execute sends a raw LogQL query unchanged and unscoped`() {
            val raw = """{source="cassandra"} |= "timed out""""
            whenever(mockLokiQueryService.query(eq(raw), any(), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.rawQuery = raw
            command.execute()

            verify(mockLokiQueryService).query(eq(raw), any(), any())
        }
    }

    @Nested
    inner class QueryOptions {
        @Test
        fun `execute uses custom time range`() {
            whenever(mockLokiQueryService.query(any(), eq("30m"), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.since = "30m"
            command.execute()

            verify(mockLokiQueryService).query(any(), eq("30m"), any())
        }

        @Test
        fun `execute uses custom limit`() {
            whenever(mockLokiQueryService.query(any(), any(), eq(500)))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.limit = 500
            command.execute()

            verify(mockLokiQueryService).query(any(), any(), eq(500))
        }
    }

    @Nested
    inner class Results {
        @Test
        fun `execute displays no logs found message`() {
            whenever(mockLokiQueryService.query(any(), any(), any()))
                .thenReturn(Result.success(emptyList()))

            val command = LogsQuery()
            command.execute()

            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("No logs found")
        }

        @Test
        fun `execute displays log entries`() {
            val logs = listOf("2024-01-01 INFO Starting", "2024-01-01 INFO Started")
            whenever(mockLokiQueryService.query(any(), any(), any()))
                .thenReturn(Result.success(logs))

            // The lines are raw output, printed as text, not an event.
            val printed = captureStdout { LogsQuery().execute() }

            assertThat(printed).contains("2024-01-01 INFO Starting\n2024-01-01 INFO Started\n", "Found 2 log entries")
            assertThat(outputHandler.messages.joinToString("\n")).doesNotContain("INFO Starting")
        }

        @Test
        fun `execute displays error on query failure`() {
            whenever(mockLokiQueryService.query(any(), any(), any()))
                .thenReturn(Result.failure(RuntimeException("Connection refused")))

            val command = LogsQuery()
            command.execute()

            val errors = outputHandler.errors.joinToString("\n") { it.first }
            assertThat(errors).contains("Connection refused")
            val output = outputHandler.messages.joinToString("\n")
            assertThat(output).contains("Tips")
        }
    }
}
