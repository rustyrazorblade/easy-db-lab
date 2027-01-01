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
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.FakeTraceQueryService
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.TraceSummary
import com.rustyrazorblade.easydblab.services.tracing.DurationSortSearch
import com.rustyrazorblade.easydblab.services.tracing.FakeSpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.OperationSpans
import com.rustyrazorblade.easydblab.services.tracing.ServiceSpans
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.core.module.dsl.factoryOf
import org.koin.dsl.module
import java.io.IOException
import java.time.Duration
import java.time.Instant

/**
 * `tracing search` end to end over a fake trace port: how the options become one request, what the
 * text and the JSON print, and what each failure prints. The clock and zone are fixed, so every
 * printed time is exact.
 */
class TracingSearchTest : BaseKoinTest() {
    private companion object {
        /** The fixed clock's now, from [TestModules.fixedTimeModule]: 10:00 in Los Angeles. */
        val NOW: Instant = Instant.parse("2026-12-19T18:00:00Z")

        /** The default window, as the messages name it in Los Angeles. */
        const val DEFAULT_WINDOW_START = "2026-12-19T09:00:00-08:00"
        const val DEFAULT_WINDOW_END = "2026-12-19T10:00:00-08:00"

        /** The DURATION column of a table row split on its column gaps. */
        const val DURATION_COLUMN = 3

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
    private val metrics = FakeSpanMetricsReader()

    override fun additionalTestModules(): List<Module> =
        listOf(
            TestModules.fixedTimeModule(),
            module {
                single<TraceQueryService> { tempo }
                single<SpanMetricsReader> { metrics }
                factoryOf(::DurationSortSearch)
            },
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
        fun `a minimum duration longer than the maximum is refused, and nothing is searched`() {
            val printed =
                failingSearch {
                    service = "x"
                    minDuration = "2s"
                    maxDuration = "1s"
                }

            assertThat(printed).contains("--min-duration 2s is longer than --max-duration 1s")
            assertThat(tempo.requests).isEmpty()
        }

        @Test
        fun `a duration too long for a query is refused naming its option`() {
            val printed =
                failingSearch {
                    service = "x"
                    maxDuration = "16000w"
                }

            assertThat(printed).contains("--max-duration: '16000w' is longer than a trace can last")
            assertThat(tempo.requests).isEmpty()
        }

        @Test
        fun `an attribute with no key is refused`() {
            val printed =
                failingSearch {
                    service = "x"
                    attributes = linkedMapOf("" to "x")
                }

            assertThat(printed).contains("--attr needs a key before '='")
            assertThat(tempo.requests).isEmpty()
        }

        @Test
        fun `an unreadable window is printed and nothing is searched`() {
            val printed =
                failingSearch {
                    service = "x"
                    window.since = "1h"
                    window.start = "-2h"
                }

            assertThat(printed).contains("--since cannot be combined with --start")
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

            assertThat(printed.lines().first()).isEqualTo("No traces matched between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END.")
        }

        @Test
        fun `an empty result lists the services that sent spans, with or without a query`() {
            metrics.services = Result.success(listOf(ServiceSpans("cassandra-easy-stress", 1200, listOf(OperationSpans("read", 1200)))))

            val filtered = search { service = "sysbench" }
            val raw = search { rawQuery = "{ }" }

            listOf(filtered, raw).forEach {
                assertThat(it).contains("No traces matched", "Services that sent spans", "cassandra-easy-stress  1200 spans")
            }
            assertThat(metrics.serviceReads).allSatisfy { (cluster, _) -> assertThat(cluster).isEqualTo("test-cluster-c1") }
        }

        @Test
        fun `an empty result with no service says where spans come from`() {
            val printed = search { service = "sysbench" }

            assertThat(printed).contains(NoSpansText.TEXT)
        }

        @Test
        fun `the hint reads at least the last minute before the window end`() {
            search {
                service = "sysbench"
                window.since = "10s"
            }

            val (_, hintWindow) = metrics.serviceReads.single()
            assertThat(hintWindow).isEqualTo(TimeWindow(NOW.minusSeconds(60), NOW))
        }

        @Test
        fun `a longer window is read as it is`() {
            search { service = "sysbench" }

            assertThat(metrics.serviceReads.single().second).isEqualTo(TimeWindow(NOW.minusSeconds(3600), NOW))
        }

        @Test
        fun `JSON prints the empty traces and no hint, and asks Mimir nothing`() {
            val printed =
                search {
                    service = "sysbench"
                    json = true
                }

            assertThat(
                Json
                    .parseToJsonElement(printed)
                    .jsonObject
                    .getValue("traces")
                    .jsonArray,
            ).isEmpty()
            assertThat(metrics.serviceReads).isEmpty()
        }

        @Test
        fun `matching traces ask Mimir nothing`() {
            returning(FAILING)

            search { service = "cassandra-easy-stress" }

            assertThat(metrics.serviceReads).isEmpty()
        }

        @Test
        fun `a failed service read prints the no-traces line then the reason and fails`() {
            metrics.services = Result.failure(BackendReadException.BackendError("Mimir", "search", 503, "overloaded", "sum(x)"))

            val printed = failingSearch { service = "sysbench" }

            assertThat(printed.lines().take(2)).containsExactly(
                "No traces matched between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END.",
                "service list unavailable: Mimir 503: overloaded over $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END",
            )
        }

        @Test
        fun `a window that has not started says Tempo was not asked, in text, and stays an empty traces in JSON`() {
            fun TracingSearch.startingNow(asJson: Boolean) {
                service = "sysbench"
                window.start = "now"
                window.end = "+1h"
                json = asJson
            }

            val text = search { startingNow(asJson = false) }
            val json = search { startingNow(asJson = true) }

            assertThat(text).contains("has not started yet").contains("Tempo was not asked").doesNotContain("No traces matched")
            assertThat(metrics.serviceReads).isEmpty()
            assertThat(
                Json
                    .parseToJsonElement(json)
                    .jsonObject
                    .getValue("traces")
                    .jsonArray,
            ).isEmpty()
        }

        @Test
        fun `control characters in a root and a host print as escapes and add no line`() {
            returning(FAILING)
            val plainLines = search { service = "x" }.trimEnd().lines().size
            returning(FAILING.copy(rootService = "api\u001b[2J", rootOperation = "read\r\nfake", hosts = listOf("db0\u009b", "db1")))

            val printed = search { service = "x" }.trimEnd()

            assertThat(printed.filter { it.isISOControl() && it != '\n' }).isEmpty()
            assertThat(printed).contains("api\\u001b[2J read\\u000d\\u000afake", "db0\\u009b+1…")
            assertThat(printed.lines()).hasSize(plainLines)
        }

        @Test
        fun `each row shows local time, root, duration, spans, the error mark and hosts`() {
            returning(FAILING, ROOTLESS)

            val printed = search { service = "cassandra-easy-stress" }

            assertThat(printed.lines()).contains(
                "0af7651916cd43dd8448eb211c80319c  09:04:05  cassandra-easy-stress read    12.5ms      4  !    app0+1…",
                "00000000000000000000000000abcdef  09:30:00  <root not received>             <1ms      -       -",
            )
        }

        @Test
        fun `a trace under a millisecond prints under 1ms, and a trace of 1ms prints its milliseconds`() {
            // Tempo leaves durationMs out below 1 ms, so the adapter reports such a trace as zero.
            val subMilli = ROOTLESS.copy(traceId = "00000000000000000000000000000001", duration = Duration.ZERO)
            val oneMilli = ROOTLESS.copy(traceId = "00000000000000000000000000000002", duration = Duration.ofMillis(1))
            returning(subMilli, oneMilli)

            val rows = search { service = "cassandra-easy-stress" }.lines().filter { it.startsWith("0000") }
            val durations = rows.map { it.split(Regex(" {2,}"))[DURATION_COLUMN] }

            assertThat(durations).containsExactly("<1ms", "1.0ms")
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
        fun `a full page of a raw query says how many matched, not that they are the newest`() {
            returning(FAILING, ROOTLESS)

            val printed =
                search {
                    rawQuery = "{ }"
                    limit = 2
                }

            assertThat(printed).contains("2 of the matching traces between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END")
            assertThat(printed).doesNotContain("newest")
        }

        @Test
        fun `a single match says it is the only one`() {
            returning(FAILING)

            val printed = search { service = "cassandra-easy-stress" }

            assertThat(printed).contains("The only matching trace between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END.")
        }

        @Test
        fun `a trace that started the day before a window inside one day prints its date`() {
            // The window is 00:00:30 to 01:00 on Dec 19 in Los Angeles; the trace started at 23:59:50 the night before.
            returning(FAILING.copy(start = Instant.parse("2026-12-19T07:59:50Z")))

            val printed =
                search {
                    service = "cassandra-easy-stress"
                    window.start = "2026-12-19T00:00:30"
                    window.end = "2026-12-19T01:00"
                }

            assertThat(printed).contains("0af7651916cd43dd8448eb211c80319c  12-18 23:59:50  ")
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

        @Test
        fun `a trace under a millisecond keeps durationMs 0 in the JSON`() {
            returning(ROOTLESS.copy(duration = Duration.ZERO))

            val printed =
                search {
                    service = "cassandra-easy-stress"
                    json = true
                }

            val trace =
                Json
                    .parseToJsonElement(printed)
                    .jsonObject
                    .getValue("traces")
                    .jsonArray
                    .single()
                    .jsonObject
            assertThat(trace.getValue("durationMs").jsonPrimitive.double).isZero()
        }
    }

    @Nested
    inner class Failures {
        @Test
        fun `a timeout names the window and suggests a shorter since or a narrower filter`() {
            tempo.result = Result.failure(BackendReadException.TimedOut("Tempo", "search"))

            val printed = failingSearch { service = "x" }

            assertThat(printed).contains(
                "Tempo did not finish the search of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END in time.",
                "Try a shorter --since, or a narrower filter",
            )
        }

        @Test
        fun `a backend error is printed with the window, its status and the query sent`() {
            tempo.result = Result.failure(BackendReadException.BackendError("Tempo", "search", 400, "parse error", "{ .x = 1 }"))

            val printed = failingSearch { service = "x" }

            assertThat(printed).contains(
                "Tempo search of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END failed with status 400: parse error",
                "Query: { .x = 1 }",
            )
        }

        @Test
        fun `control characters in the backend's body print as escapes`() {
            tempo.result =
                Result.failure(BackendReadException.BadResponse("Tempo", "search", 200, "<h\u001b[2J\r>", IllegalArgumentException("x")))

            val printed = failingSearch { service = "x" }

            assertThat(printed.filter { it.isISOControl() && it != '\n' }).isEmpty()
            assertThat(printed).contains("not a search result: <h\\u001b[2J\\u000d>")
        }

        @Test
        fun `a body that is not a search result is printed with the window, the backend and the body`() {
            tempo.result =
                Result.failure(BackendReadException.BadResponse("Tempo", "search", 200, "<html>", IllegalArgumentException("not JSON")))

            val printed = failingSearch { service = "x" }

            assertThat(printed).contains(
                "Tempo answered the search of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END with status 200 " +
                    "and a body that is not a search result: <html>",
            )
        }

        @Test
        fun `an unreachable backend is printed with the backend, the window and the cause`() {
            tempo.result = Result.failure(BackendReadException.Unreachable("Tempo", "search", IOException("Connection refused")))

            val printed = failingSearch { service = "x" }

            assertThat(printed).contains(
                "Could not reach Tempo for the search of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END: Connection refused",
            )
        }

        @Test
        fun `an unexpected failure is printed with the window and the command fails`() {
            tempo.result = Result.failure(IllegalStateException("No control node found."))

            val printed = failingSearch { service = "x" }

            assertThat(printed).contains("Trace search of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END failed: No control node found.")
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
