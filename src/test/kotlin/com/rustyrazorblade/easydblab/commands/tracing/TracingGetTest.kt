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
import com.rustyrazorblade.easydblab.services.SpanRecord
import com.rustyrazorblade.easydblab.services.TraceDetail
import com.rustyrazorblade.easydblab.services.TraceLookup
import com.rustyrazorblade.easydblab.services.TraceQueryService
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.koin.core.module.Module
import org.koin.dsl.module
import picocli.CommandLine
import java.io.IOException
import java.time.Duration
import java.time.Instant

/**
 * `tracing get` end to end over a fake trace port: how the ID and the options become one lookup,
 * what the text and the JSON print, and what each failure prints. The clock and zone are fixed.
 */
class TracingGetTest : BaseKoinTest() {
    private companion object {
        val NOW: Instant = Instant.parse("2026-12-19T18:00:00Z")
        const val ID = "0af7651916cd43dd8448eb211c80319c"
        const val DEFAULT_WINDOW = "2026-12-19T09:00:00-08:00 and 2026-12-19T10:00:00-08:00"
        val BEGIN: Instant = Instant.parse("2026-12-19T17:04:05Z")

        /** A span of cluster `test-cluster-c1` at [offsetMs] after [BEGIN]; [label] is "service operation". */
        fun record(
            id: String,
            parent: String?,
            offsetMs: LongRange,
            label: String,
            host: String,
        ): SpanRecord {
            val (service, operation) = label.split(" ")
            return SpanRecord(
                id,
                parent,
                service,
                operation,
                BEGIN.plusMillis(offsetMs.first),
                BEGIN.plusMillis(offsetMs.last),
                false,
                host,
                "test-cluster-c1",
                emptyMap(),
            )
        }

        /** A 100 ms request over two folded reads, one in error, from this cluster. */
        val DETAIL =
            TraceDetail(
                traceId = ID,
                spans =
                    listOf(
                        record("root", null, 0L..100L, "api handle", "app0").copy(attributes = mapOf("k" to "v")),
                        record("r1", "root", 10L..20L, "cass read", "db0"),
                        record("r2", "root", 30L..50L, "cass read", "db1").copy(error = true),
                    ),
                partialMessage = "failed to combine",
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
        getKoin().get<ClusterStateManager>().replace(
            ClusterState(
                name = "test-cluster",
                clusterId = "c1",
                initConfig = InitConfig(target = AwsInitConfig()),
                target = TestProfiles.awsTarget(),
            ),
        )
        tempo.traceResult = found(DETAIL.copy(partialMessage = null))
    }

    private fun found(detail: TraceDetail): Result<TraceLookup> = Result.success(TraceLookup.Found(detail))

    private fun get(configure: TracingGet.() -> Unit = {}): String =
        captureStdout { TracingGet().apply { traceId = ID }.apply(configure).execute() }.trimEnd()

    private fun failingGet(configure: TracingGet.() -> Unit = {}): String =
        captureStdout {
            assertThatThrownBy { TracingGet().apply { traceId = ID }.apply(configure).execute() }
                .isInstanceOf(CommandFailedException::class.java)
        }

    @ParameterizedTest
    @ValueSource(strings = ["", "xyz", "0af7-6519", "0af7651916cd43dd8448eb211c80319c0", " abc", "0x1f"])
    fun `an ID that is not 1 to 32 hex digits is refused and nothing is looked up`(bad: String) {
        val printed = failingGet { traceId = bad }

        assertThat(printed).contains("is not a trace ID")
        assertThat(tempo.lookups).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["1", "abcdef", "ABCDEF", "00000000000000ab", "0000000000000000000000000000abcd", "0AF7651916CD43DD8448EB211C80319C"],
    )
    fun `an ID of 1 to 32 hex digits is lowercased and padded to 32`(id: String) {
        get { traceId = id }

        assertThat(tempo.lookups.single().first).isEqualTo(id.lowercase().padStart(32, '0')).hasSize(32)
    }

    @Test
    fun `a 31-digit ID from Tempo is padded and the trace prints`() {
        val shortId = ID.drop(1)

        val printed = get { traceId = shortId }

        assertThat(printed).startsWith("trace 0$shortId  start")
    }

    @Test
    fun `the lookup carries the ID and the default one-hour window`() {
        get()

        assertThat(tempo.lookups.single()).isEqualTo(ID to TimeWindow(NOW.minusSeconds(3600), NOW))
    }

    @Test
    fun `the exact command a search prints parses and looks up that ID and window`() {
        val hint = TraceGetHint.command(ID, BEGIN, Duration.ofNanos(12_500_000))
        val command = TracingGet()

        CommandLine(command).parseArgs(*hint.removePrefix("easy-db-lab tracing get ").split(" ").toTypedArray())
        captureStdout { command.execute() }

        assertThat(tempo.lookups.single())
            .isEqualTo(ID to TimeWindow(Instant.parse("2026-12-19T16:59:05Z"), Instant.parse("2026-12-19T17:09:06Z")))
    }

    @Test
    fun `a trace from this cluster prints the tree with no cluster note`() {
        val printed = get()

        assertThat(printed.lines()).containsExactly(
            "trace $ID  start 09:04:05  duration 100.0ms  spans 3  services 2",
            "api handle  100.0ms  self 70.0ms  app0",
            "  ×2 cass read  p50 10.0ms  max 20.0ms  self 30.0ms  db0+1  !1",
        )
    }

    @Test
    fun `the tree options reach the tree`() {
        val printed =
            get {
                noCollapse = true
                minDuration = "15ms"
                attributes = true
            }

        assertThat(printed.lines()).containsExactly(
            "trace $ID  start 09:04:05  duration 100.0ms  spans 3  services 2",
            "api handle  100.0ms  self 70.0ms  app0",
            "    k=v",
            "  cass read  20.0ms  self 20.0ms  db1  !",
            "",
            "hid 1 span under 15.0ms (--min-duration)",
        )
    }

    @Test
    fun `the critical path option reaches the tree`() {
        tempo.traceResult =
            found(
                TraceDetail(
                    ID,
                    listOf(
                        record("root", null, 0L..100L, "api handle", "app0"),
                        record("long", "root", 10L..90L, "cass read", "db0"),
                        record("inside", "root", 20L..30L, "cass write", "db1"),
                    ),
                ),
            )

        val printed = get { criticalPath = true }

        assertThat(printed.lines().drop(1)).containsExactly(
            "api handle  100.0ms  self 20.0ms  app0",
            "  cass read  80.0ms  self 80.0ms  db0",
        )
    }

    @Test
    fun `the depth and max-lines options reach the tree and the render`() {
        assertThat(get { depth = 1 }.lines().takeLast(2)).containsExactly("", "cut 2 spans below depth 1 (--depth)")
        assertThat(get { maxLines = 1 }.lines().drop(1)).containsExactly(
            "api handle  100.0ms  self 70.0ms  app0",
            "",
            "printed 1 of 2 lines (--max-lines 0 prints all)",
        )
    }

    @Test
    fun `a telemetry-redirect cluster is refused and nothing is looked up`() {
        getKoin().get<ClusterStateManager>().replace(
            ClusterState(
                name = "test-cluster",
                clusterId = "c1",
                initConfig = InitConfig(target = AwsInitConfig(), telemetryRedirect = TelemetryRedirect.fromBaseHost("10.0.0.9")),
                target = TestProfiles.awsTarget(),
            ),
        )

        assertThatThrownBy { TracingGet().apply { traceId = ID }.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("telemetry-redirect")
        assertThat(tempo.lookups).isEmpty()
    }

    @Test
    fun `control characters in a failure's body print as escapes`() {
        tempo.traceResult = Result.failure(BackendReadException.BackendError("Tempo", "search", 500, "boom\u001b[2J\r\nfake", "/api"))

        val printed = failingGet().trim()

        assertThat(printed.filter(Char::isISOControl)).isEmpty()
        assertThat(printed).endsWith("with status 500: boom\\u001b[2J\\u000d\\u000afake")
    }

    @Test
    fun `a trace of another cluster says so`() {
        tempo.traceResult = found(DETAIL.copy(partialMessage = null, spans = DETAIL.spans.map { it.copy(cluster = "other-c9") }))

        assertThat(get().lines()[1]).isEqualTo("(from cluster other-c9)")
    }

    @Test
    fun `a partial trace prints Tempo's message`() {
        tempo.traceResult = found(DETAIL)

        assertThat(get().lines()[1]).isEqualTo("(partial trace: failed to combine)")
    }

    @Test
    fun `a trace Tempo does not hold exits non-zero naming the window`() {
        tempo.traceResult = Result.success(TraceLookup.NotFound)

        val printed = failingGet()

        assertThat(printed.trim()).isEqualTo("trace $ID not found between $DEFAULT_WINDOW; widen the window with --since or --start")
    }

    @Test
    fun `a trace Tempo holds with no span in the window exits non-zero saying it exists`() {
        tempo.traceResult = Result.success(TraceLookup.OutsideWindow)

        val printed = failingGet()

        assertThat(printed.trim())
            .isEqualTo("trace $ID exists but has no span between $DEFAULT_WINDOW; widen the window with --since or --start")
    }

    @ParameterizedTest
    @ValueSource(strings = ["2026-12-19T18:00:00Z", "2026-12-19T18:00:00.900Z", "2026-12-19T19:00:00Z"])
    fun `a window that starts now or later is refused naming --start and --end, and nothing is looked up`(start: String) {
        val printed =
            failingGet {
                window.start = start
                window.end = "2026-12-19T20:00:00Z"
            }

        assertThat(printed).contains("--start").contains("--end").doesNotContain("--since")
        assertThat(tempo.lookups).isEmpty()
    }

    @Test
    fun `the JSON is the tracing get v1 schema`() {
        tempo.traceResult = found(DETAIL)

        val printed = get { json = true }

        val golden = checkNotNull(javaClass.getResource("get-v1.json")) { "golden file missing" }.readText()
        assertThat(Json.parseToJsonElement(printed)).isEqualTo(Json.parseToJsonElement(golden))
    }

    @Test
    fun `the JSON carries span attributes only with the option`() {
        fun rootAttributes(json: String) =
            Json
                .parseToJsonElement(json)
                .jsonObject
                .getValue("roots")
                .jsonArray
                .single()
                .jsonObject
                .getValue("attributes")

        assertThat(rootAttributes(get { this.json = true })).isEqualTo(JsonNull)
        assertThat(
            rootAttributes(
                get {
                    this.json = true
                    attributes = true
                },
            ).jsonObject.getValue("k").jsonPrimitive.content,
        ).isEqualTo("v")
    }

    @Test
    fun `each failure kind prints the window and fails`() {
        val cases =
            mapOf(
                BackendReadException.TimedOut("Tempo", "search") to "Tempo did not finish the lookup of trace $ID",
                BackendReadException.BackendError("Tempo", "search", 500, "boom", "/api/v2/traces/$ID") to "with status 500: boom",
                BackendReadException.Unreachable("Tempo", "search", IOException("refused")) to
                    "Could not reach Tempo for the lookup of trace $ID",
                BackendReadException.BadResponse("Tempo", "search", 200, "<html>", IllegalArgumentException("not JSON")) to
                    "with status 200 and a body that is not a trace: <html>",
                IllegalStateException("odd") to "Trace lookup failed for the lookup of trace $ID",
            )
        cases.forEach { (failure, expected) ->
            tempo.traceResult = Result.failure(failure)

            assertThat(failingGet()).contains(expected).contains(DEFAULT_WINDOW)
        }
    }

    @Test
    fun `a bad option is refused and nothing is looked up`() {
        assertThat(failingGet { depth = 0 }).contains("--depth must be at least 1")
        assertThat(failingGet { maxLines = -1 }).contains("--max-lines must not be negative")
        assertThat(failingGet { minDuration = "fast" }).contains("--min-duration: Cannot read duration 'fast'")
        assertThat(failingGet { window.since = "soon" }).contains("soon")
        assertThat(tempo.lookups).isEmpty()
    }

    @Test
    fun `a bad --max-lines with a bad ID fails before any lookup`() {
        failingGet {
            traceId = "../x"
            maxLines = -1
        }

        assertThat(tempo.lookups).isEmpty()
    }
}
