package com.rustyrazorblade.easydblab.commands.tracing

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
import com.rustyrazorblade.easydblab.services.FakeTraceQueryService
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.TraceSummary
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import java.io.IOException
import java.time.Duration
import java.time.Instant

class TracingSearchTest : BaseKoinTest() {
    private companion object {
        /** The fixed clock's now, from [TestModules.fixedTimeModule]: 10:00 in Los Angeles. */
        val NOW: Instant = Instant.parse("2026-12-19T18:00:00Z")

        /** The default window, as the messages name it in Los Angeles. */
        const val DEFAULT_WINDOW_START = "2026-12-19T09:00:00-08:00"
        const val DEFAULT_WINDOW_END = "2026-12-19T10:00:00-08:00"

        /** A trace with every field known, an error span, and more matched spans than Tempo returned. */
        val FAILING =
            TraceSummary(
                traceId = "0af7651916cd43dd8448eb211c80319c",
                start = Instant.parse("2026-12-19T17:04:05Z"),
                rootService = "cassandra-easy-stress",
                rootOperation = "read",
                duration = Duration.ofNanos(12_500_000),
                spanCount = 4,
                errorSpanCount = 1,
                hosts = listOf("app0", "db1"),
                moreHosts = true,
            )

        /** A trace whose root span has not arrived and whose counts are unknown, with a leading-zero ID. */
        val ROOTLESS =
            TraceSummary(
                traceId = "00000000000000000000000000abcdef",
                start = Instant.parse("2026-12-19T17:30:00.500Z"),
                rootService = null,
                rootOperation = null,
                duration = Duration.ofNanos(850_000),
                spanCount = null,
                errorSpanCount = null,
                hosts = emptyList(),
                moreHosts = false,
            )
    }

    private val tempo = FakeTraceQueryService()

    override fun additionalTestModules(): List<Module> =
        listOf(
            TestModules.fixedTimeModule(),
            module { single<TraceQueryService> { tempo } },
        )

    @BeforeEach
    fun seedCluster() {
        getKoin().get<ClusterStateManager>().replace(clusterState(InitConfig(target = AwsInitConfig())))
    }

    private fun clusterState(initConfig: InitConfig) =
        ClusterState(name = "test-cluster", clusterId = "c1", initConfig = initConfig, target = TestProfiles.awsTarget())

    private fun search(configure: TracingSearch.() -> Unit): String = captureStdout { TracingSearch().apply(configure).execute() }

    /** Runs a search that must fail, and returns what it printed: the reporter prints nothing for a [CommandFailedException]. */
    private fun failingSearch(configure: TracingSearch.() -> Unit): String =
        captureStdout {
            assertThatThrownBy { TracingSearch().apply(configure).execute() }.isInstanceOf(CommandFailedException::class.java)
        }

    private fun returning(vararg traces: TraceSummary) {
        tempo.result = Result.success(TraceSearchResult(traces.toList(), inspectedBytes = 1_048_576))
    }

    @Nested
    inner class Criteria {
        @Test
        fun `the filter options become one cluster-scoped filter over the last hour, newest first`() {
            search {
                service = "cassandra-easy-stress"
                operation = "read"
                minDuration = "500ms"
                maxDuration = "1m30s"
                errors = true
                attributes = linkedMapOf("http.status_code" to "500")
                host = "app1"
            }

            val request = tempo.requests.single()
            assertThat(request.criteria).isEqualTo(
                TraceCriteria.Filter(
                    cluster = "test-cluster-c1",
                    service = "cassandra-easy-stress",
                    operation = "read",
                    minDuration = Duration.ofMillis(500),
                    maxDuration = Duration.ofSeconds(90),
                    errorsOnly = true,
                    attributes = mapOf("http.status_code" to "500"),
                    host = "app1",
                ),
            )
            assertThat(request.window).isEqualTo(TimeWindow(NOW.minusSeconds(3600), NOW))
            assertThat(request.limit).isEqualTo(20)
            assertThat(request.order).isEqualTo(TraceOrder.RECENT)
        }

        @Test
        fun `a raw query is sent unchanged and unscoped`() {
            val raw = """{ resource.service.name = "qa-synthetic" }"""

            search { rawQuery = raw }

            assertThat(tempo.requests.single().criteria).isEqualTo(TraceCriteria.Native(raw))
        }

        @Test
        fun `service is required without a query, and nothing is searched`() {
            val printed = failingSearch { operation = "read" }

            assertThat(printed).contains("--service (-s) is required")
            assertThat(tempo.requests).isEmpty()
        }

        @Test
        fun `a raw query with filter options is refused naming every option set`() {
            val printed =
                failingSearch {
                    rawQuery = "{ }"
                    service = "x"
                    errors = true
                    host = "db0"
                }

            assertThat(printed).contains("--query cannot be combined with --service, --errors, --host:")
            assertThat(tempo.requests).isEmpty()
        }

        @Test
        fun `an unreadable duration fails naming its option`() {
            val printed =
                failingSearch {
                    service = "x"
                    minDuration = "fast"
                }

            assertThat(printed).contains("--min-duration: Cannot read duration 'fast'")
            assertThat(tempo.requests).isEmpty()
        }

        @Test
        fun `a limit that is not positive is refused`() {
            val printed =
                failingSearch {
                    service = "x"
                    limit = 0
                }

            assertThat(printed).contains("--limit must be positive")
            assertThat(tempo.requests).isEmpty()
        }

        @Test
        fun `the sort converter reads the name the user types and refuses others`() {
            val converter = SearchSortConverter()

            assertThat(converter.convert("recent")).isEqualTo(SearchSort.RECENT)
            assertThatThrownBy { converter.convert("RECENT") }.hasMessageContaining("use recent")
        }
    }

    @Nested
    inner class Text {
        @Test
        fun `an empty result names the window and succeeds`() {
            val printed = search { service = "sysbench" }

            assertThat(printed.trim()).isEqualTo("No traces matched between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END.")
        }

        @Test
        fun `each row shows local time, root, duration, spans, the error mark and hosts`() {
            returning(FAILING, ROOTLESS)

            val printed = search { service = "cassandra-easy-stress" }

            assertThat(printed.lines()).contains(
                "0af7651916cd43dd8448eb211c80319c  09:04:05  cassandra-easy-stress read    12.5ms      4  !    app0+1…",
                "00000000000000000000000000abcdef  09:30:00  <root not received>            850µs      -       -",
            )
        }

        @Test
        fun `the footer prints a tracing get command for the first row in UTC instants`() {
            returning(FAILING, ROOTLESS)

            val printed = search { service = "cassandra-easy-stress" }

            // Five minutes either side of 17:04:05 to 17:04:05.0125, the end rounded up to a whole second.
            assertThat(printed).contains(
                "Open the first: easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c " +
                    "--start 2026-12-19T16:59:05Z --end 2026-12-19T17:09:06Z",
            )
            assertThat(printed).contains("All 2 matching traces between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END.")
        }

        @Test
        fun `a full page says the rows are the newest matches`() {
            returning(FAILING, ROOTLESS)

            val printed =
                search {
                    service = "cassandra-easy-stress"
                    limit = 2
                }

            assertThat(printed).contains("The 2 newest matching traces between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END")
        }

        @Test
        fun `a window that crosses local midnight prints the date with each time`() {
            // 00:10 on Dec 19 in Los Angeles, inside a window from 23:30 the night before.
            returning(FAILING.copy(start = Instant.parse("2026-12-19T08:10:00Z")))

            val printed =
                search {
                    service = "cassandra-easy-stress"
                    window.start = "2026-12-18T23:30"
                    window.end = "2026-12-19T00:30"
                }

            assertThat(printed).contains("0af7651916cd43dd8448eb211c80319c  12-19 00:10:00  ")
        }
    }

    @Nested
    inner class JsonOutput {
        @Test
        fun `the JSON is the tracing search v1 schema`() {
            returning(FAILING, ROOTLESS)

            val printed =
                search {
                    service = "cassandra-easy-stress"
                    json = true
                }

            val golden = checkNotNull(javaClass.getResource("search-v1.json")) { "golden file missing" }.readText()
            assertThat(Json.parseToJsonElement(printed)).isEqualTo(Json.parseToJsonElement(golden))
        }
    }

    @Nested
    inner class Failures {
        @Test
        fun `a timeout names the window and suggests a shorter since or a narrower filter`() {
            tempo.result = Result.failure(TraceSearchException.TimedOut("Tempo"))

            val printed = failingSearch { service = "x" }

            assertThat(printed).contains(
                "Tempo did not finish the search of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END in time.",
                "Try a shorter --since, or a narrower filter",
            )
        }

        @Test
        fun `a backend error is printed with its status and the command fails`() {
            tempo.result = Result.failure(TraceSearchException.BackendError("Tempo", 500, "internal error"))

            val printed = failingSearch { service = "x" }

            assertThat(printed).contains("Tempo search failed with status 500: internal error")
        }

        @Test
        fun `an unreachable backend is printed with the window and the command fails`() {
            tempo.result = Result.failure(IOException("Connection refused"))

            val printed = failingSearch { service = "x" }

            assertThat(printed).contains("Trace search of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END failed: Connection refused")
        }

        @Test
        fun `a telemetry-redirect cluster is refused and nothing is searched`() {
            getKoin().get<ClusterStateManager>().replace(
                clusterState(InitConfig(target = AwsInitConfig(), telemetryRedirect = TelemetryRedirect.fromBaseHost("10.0.0.9"))),
            )

            assertThatThrownBy { TracingSearch().apply { service = "x" }.execute() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("telemetry-redirect")
            assertThat(tempo.requests).isEmpty()
        }
    }
}
