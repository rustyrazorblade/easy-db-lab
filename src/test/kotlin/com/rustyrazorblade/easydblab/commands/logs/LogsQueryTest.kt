package com.rustyrazorblade.easydblab.commands.logs

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestModules
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.captureStdout
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.services.FakeLokiQueryService
import com.rustyrazorblade.easydblab.services.LokiQueryService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Instant

class LogsQueryTest : BaseKoinTest() {
    private companion object {
        /** The stream selector every query without `-q` starts with: the current cluster. */
        const val CLUSTER = """{cluster="test-cluster-c1"}"""

        /** The fixed clock's now, from [TestModules.fixedTimeModule]. */
        val NOW: Instant = Instant.parse("2026-12-19T18:00:00Z")
    }

    private val loki = FakeLokiQueryService()
    private lateinit var mockClusterStateManager: ClusterStateManager

    override fun additionalTestModules(): List<Module> =
        listOf(
            TestModules.fixedTimeModule(),
            module {
                single<LokiQueryService> { loki }
                single<ClusterStateManager> { mockClusterStateManager }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockClusterStateManager = mock()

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

    private fun runQuery(configure: LogsQuery.() -> Unit = {}): String = captureStdout { LogsQuery().apply(configure).execute() }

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

        assertThatThrownBy { LogsQuery().execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("telemetry-redirect")

        assertThat(loki.calls).isEmpty()
    }

    @Nested
    inner class QueryBuilding {
        @Test
        fun `execute queries every line of the current cluster with no filters`() {
            runQuery()

            assertThat(loki.calls.single().logql).isEqualTo(CLUSTER)
            assertThat(loki.calls.single().limit).isEqualTo(100)
        }

        @Test
        fun `execute builds query with source filter`() {
            runQuery { source = "cassandra" }

            assertThat(loki.calls.single().logql).isEqualTo("""{cluster="test-cluster-c1", service_name="cassandra"}""")
        }

        @Test
        fun `execute builds query with host filter`() {
            runQuery { host = "db0" }

            assertThat(loki.calls.single().logql).isEqualTo("""$CLUSTER | host_name="db0"""")
        }

        @Test
        fun `execute builds query with multiple filters`() {
            runQuery {
                source = "cassandra"
                host = "db0"
            }

            assertThat(loki.calls.single().logql).isEqualTo("""{cluster="test-cluster-c1", service_name="cassandra"} | host_name="db0"""")
        }

        @Test
        fun `execute builds query with unit filter`() {
            runQuery { unit = "docker.service" }

            assertThat(loki.calls.single().logql).isEqualTo("""$CLUSTER | systemd_unit="docker.service"""")
        }

        @Test
        fun `execute builds query with grep filter`() {
            runQuery { grep = "OutOfMemory" }

            assertThat(loki.calls.single().logql).isEqualTo("""$CLUSTER |= "OutOfMemory"""")
        }

        @Test
        fun `execute sends a raw LogQL query unchanged and unscoped`() {
            val raw = """{source="cassandra"} |= "timed out""""

            runQuery { rawQuery = raw }

            assertThat(loki.calls.single().logql).isEqualTo(raw)
        }
    }

    @Nested
    inner class Window {
        @Test
        fun `with no option the window is the last hour ending now`() {
            runQuery()

            assertThat(loki.calls.single().window).isEqualTo(TimeWindow(NOW.minusSeconds(3600), NOW))
        }

        @Test
        fun `since looks back from now`() {
            runQuery { window.since = "30m" }

            assertThat(loki.calls.single().window).isEqualTo(TimeWindow(NOW.minusSeconds(1800), NOW))
        }

        @Test
        fun `start and end reach Loki as the window`() {
            runQuery {
                window.start = "-30m"
                window.end = "-10m"
            }

            assertThat(loki.calls.single().window).isEqualTo(TimeWindow(NOW.minusSeconds(1800), NOW.minusSeconds(600)))
        }

        @Test
        fun `since with start is printed, fails the command, and nothing is queried`() {
            val printed =
                captureStdout {
                    assertThatThrownBy {
                        LogsQuery()
                            .apply {
                                window.since = "1h"
                                window.start = "-2h"
                            }.execute()
                    }.isInstanceOf(CommandFailedException::class.java)
                }

            assertThat(printed).contains("--since cannot be combined with --start")

            assertThat(loki.calls).isEmpty()
        }

        @Test
        fun `the printed window names the offset in the local zone`() {
            val printed = runQuery()

            assertThat(printed).contains("2026-12-19T09:00:00-08:00 to 2026-12-19T10:00:00-08:00")
        }
    }

    @Nested
    inner class Results {
        @Test
        fun `execute uses custom limit`() {
            runQuery { limit = 500 }

            assertThat(loki.calls.single().limit).isEqualTo(500)
        }

        @Test
        fun `execute displays no logs found message and succeeds`() {
            val printed = runQuery()

            assertThat(printed).contains("No logs found")
        }

        @Test
        fun `execute displays log entries`() {
            loki.result = Result.success(listOf("2024-01-01 INFO Starting", "2024-01-01 INFO Started"))

            val printed = runQuery()

            assertThat(printed).contains("2024-01-01 INFO Starting\n2024-01-01 INFO Started\n", "Found 2 log entries")
        }

        @Test
        fun `a Loki failure fails the command with the reason and tips`() {
            loki.result = Result.failure(RuntimeException("Connection refused"))

            val printed =
                captureStdout {
                    assertThatThrownBy { LogsQuery().execute() }
                        .isInstanceOf(CommandFailedException::class.java)
                        .hasMessageContaining("Connection refused")
                }

            // The failure reporter prints nothing for a CommandFailedException, so the command must.
            assertThat(printed).contains("Failed to query logs: Connection refused", "Tips")
        }
    }
}
