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
import com.rustyrazorblade.easydblab.services.ExemplarSeries
import com.rustyrazorblade.easydblab.services.MimirQueryService
import com.rustyrazorblade.easydblab.services.PromQueryResult
import com.rustyrazorblade.easydblab.services.PromSelector
import com.rustyrazorblade.easydblab.services.tracing.AggregateGroup
import com.rustyrazorblade.easydblab.services.tracing.AggregateQuery
import com.rustyrazorblade.easydblab.services.tracing.FakeSpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.ServiceSpans
import com.rustyrazorblade.easydblab.services.tracing.SpanBuckets
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplar
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplarLookupFailed
import com.rustyrazorblade.easydblab.services.tracing.SpanGrouping
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.mimir.MimirSpanMetricsReader
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.koin.core.module.Module
import org.koin.dsl.module
import picocli.CommandLine
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * `tracing aggregate` end to end over a fake span-metrics port: the table text, each sort, the
 * limit, the footer command, the JSON, the usage errors and the refusals. The clock and zone are
 * fixed, and the histograms are chosen so each percentile is a number worked out by hand from
 * Prometheus's `histogram_quantile` rule.
 */
class TracingAggregateTest : BaseKoinTest() {
    private companion object {
        val NOW: Instant = Instant.parse("2026-12-19T18:00:00Z")
        const val START = "2026-12-19T09:00:00-08:00"
        const val END = "2026-12-19T10:00:00-08:00"
        const val SERVICE = "cassandra-easy-stress"
        const val TRACE_ID = "0123456789abcdef0123456789abcdef"
        val EXEMPLAR_TIME: Instant = Instant.parse("2026-12-19T17:30:00Z")

        /** Bounds 2ms, 10ms, 100ms, 800ms, 10s and +Inf, with the cumulative count of each. */
        fun histogram(vararg cumulative: Double): SpanBuckets =
            SpanBuckets.of(listOf("2", "10", "100", "800", "10000", "+Inf").zip(cumulative.toList()))

        /**
         * 100 spans, 5 of them errors, 90 up to 10ms and 8 up to 800ms: p50 6.4ms, p95 537.5ms,
         * p99 and the max bucket above the top bucket.
         */
        val READ = AggregateGroup("read", histogram(0.0, 90.0, 90.0, 98.0, 98.0, 100.0), errorCount = 5.0)

        /** The slowest sampled span of [READ]; the other groups have none. */
        val READ_EXEMPLAR = SpanExemplar(TRACE_ID, 12000.0, EXEMPLAR_TIME)

        /** 50 spans between 10ms and 100ms, no error and no exemplar: p50 55ms, p95 95.5ms, p99 99.1ms, max bucket 100ms. */
        val WRITE = AggregateGroup("write", histogram(0.0, 0.0, 50.0, 50.0, 50.0, 50.0), errorCount = 0.0)

        /** 10 spans between 100ms and 800ms, all errors: p50 450ms, p95 765ms, p99 793ms, max bucket 800ms. */
        val SCAN = AggregateGroup("scan", histogram(0.0, 0.0, 0.0, 10.0, 10.0, 10.0), errorCount = 10.0)

        const val TABLE_HEADER = "GROUP  COUNT  RATE/S   ERR%    P50      P95     P99  MAX BUCKET  EXEMPLAR"
        val READ_ROW = "read     100    0.03    5.0  6.4ms  537.5ms    >10s        >10s  $TRACE_ID"
        const val SCAN_ROW = "scan      10    0.00  100.0  450ms    765ms   793ms      ≤800ms  -"
        const val WRITE_ROW = "write     50    0.01    0.0   55ms   95.5ms  99.1ms      ≤100ms  -"

        const val HEADER =
            "$SERVICE by operation, sorted by p99.\n" +
                "Percentiles are read from histogram buckets (2ms to 10s); >10s means above the top bucket."
        const val COUNTS_NOTE =
            "Spans sent between $START and $END. " +
                "Counts are spans sent, not requests: a producer may sample its traces (the stress job sends 1% of requests)."
        const val TRACE_COMMAND =
            "easy-db-lab tracing get $TRACE_ID --start 2026-12-19T17:25:00Z --end 2026-12-19T17:35:00Z"
    }

    private val metrics = FakeSpanMetricsReader()

    override fun additionalTestModules(): List<Module> =
        listOf(
            TestModules.fixedTimeModule(),
            module { single<SpanMetricsReader> { metrics } },
        )

    @BeforeEach
    fun seedCluster() {
        replaceCluster(InitConfig(target = AwsInitConfig()))
        metrics.aggregate = Result.success(listOf(WRITE, READ, SCAN))
        metrics.exemplars = Result.success(mapOf("read" to READ_EXEMPLAR))
    }

    private fun replaceCluster(initConfig: InitConfig) {
        getKoin().get<ClusterStateManager>().replace(
            ClusterState(name = "test-cluster", clusterId = "c1", initConfig = initConfig, target = TestProfiles.awsTarget()),
        )
    }

    /** Parses [args] the way the shell does, so a converter and an option name are part of the test, and runs the command. */
    private fun aggregate(vararg args: String): String =
        captureStdout {
            val command = TracingAggregate()
            CommandLine(command).parseArgs("-s", SERVICE, *args)
            command.execute()
        }

    private fun failingAggregate(configure: TracingAggregate.() -> Unit = { service = SERVICE }): String =
        captureStdout {
            assertThatThrownBy { TracingAggregate().apply(configure).execute() }.isInstanceOf(CommandFailedException::class.java)
        }

    /** The group of each table row, in print order. */
    private fun rowKeys(printed: String): List<String> =
        printed.lines().map { it.substringBefore(' ') }.filter { it in setOf("read", "write", "scan") }

    @Test
    fun `the default prints the table sorted by p99 with the header and the footer command`() {
        assertThat(aggregate()).isEqualTo(
            listOf(HEADER, TABLE_HEADER, READ_ROW, SCAN_ROW, WRITE_ROW, "", COUNTS_NOTE, "Slowest sampled trace of read: $TRACE_COMMAND")
                .joinToString("\n", postfix = "\n"),
        )
    }

    @Test
    fun `it asks for this cluster and service over the last hour, grouped by operation`() {
        aggregate()

        assertThat(metrics.aggregateReads)
            .containsExactly(AggregateQuery("test-cluster-c1", SERVICE, TimeWindow(NOW.minusSeconds(3600), NOW), SpanGrouping.OPERATION))
    }

    @ParameterizedTest
    @EnumSource(SpanGrouping::class)
    fun `each --by value groups by its label`(grouping: SpanGrouping) {
        aggregate("--by", grouping.option)

        assertThat(metrics.aggregateReads.single().by).isEqualTo(grouping)
    }

    @ParameterizedTest
    @ValueSource(strings = ["service", "operaton", ""])
    fun `an unknown --by value is a usage error that lists the valid values`(value: String) {
        assertThatThrownBy { CommandLine(TracingAggregate()).parseArgs("-s", SERVICE, "--by", value) }
            .isInstanceOf(CommandLine.ParameterException::class.java)
            .hasMessageContaining(SpanGrouping.entries.joinToString(", ") { it.option })
        assertThat(metrics.aggregateReads).isEmpty()
    }

    @Test
    fun `an unknown --sort value is a usage error that lists the valid values`() {
        assertThatThrownBy { CommandLine(TracingAggregate()).parseArgs("-s", SERVICE, "--sort", "p50") }
            .isInstanceOf(CommandLine.ParameterException::class.java)
            .hasMessageContaining("p99, rate, errors")
    }

    @Test
    fun `a missing --service is a usage error`() {
        assertThatThrownBy { CommandLine(TracingAggregate()).parseArgs("--by", "host") }
            .isInstanceOf(CommandLine.MissingParameterException::class.java)
    }

    @ParameterizedTest
    @ValueSource(strings = ["p99:read,scan,write", "rate:read,write,scan", "errors:scan,read,write"])
    fun `each sort orders the rows descending`(case: String) {
        val (sort, expected) = case.split(':')

        assertThat(rowKeys(aggregate("--sort", sort))).containsExactlyElementsOf(expected.split(','))
    }

    @Test
    fun `a tie keeps the groups in key order`() {
        val tied = listOf("b", "c", "a").map { READ.copy(key = it) }
        metrics.aggregate = Result.success(tied)

        val printed = aggregate("--sort", "rate")

        assertThat(printed.lines().map { it.substringBefore(' ') }.filter { it in setOf("a", "b", "c") }).containsExactly("a", "b", "c")
    }

    @Test
    fun `a value above the top bucket prints as above the top bound, never as a number`() {
        val row = aggregate().lines().single { it.startsWith("read ") }

        assertThat(Regex(">10s").findAll(row).count()).isEqualTo(2)
        assertThat(row).doesNotContain("10000").doesNotContain("10.00s")
    }

    @Test
    fun `limit cuts the rows and says how many groups were left out`() {
        val printed = aggregate("--limit", "2")

        assertThat(rowKeys(printed)).containsExactly("read", "scan")
        assertThat(printed.lines()).contains("+1 more groups")
    }

    @Test
    fun `the footer command is for the first shown row that has an exemplar`() {
        metrics.aggregate = Result.success(listOf(WRITE, SCAN, READ))

        val printed = aggregate("--sort", "errors", "--limit", "3")

        assertThat(printed.trimEnd().lines().last()).isEqualTo("Slowest sampled trace of read: $TRACE_COMMAND")
    }

    /**
     * The exemplars are read after the sort and the limit, for the rows shown and only them, in the
     * table and in the JSON alike, so a high-cardinality `--by` with a small `--limit` asks Mimir
     * for a few groups, not every group.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "'' | read,scan,write",
            "--limit 2 | read,scan",
            "--sort rate --limit 2 | read,write",
            "--json --limit 1 | read",
            "--json | read,scan,write",
        ],
    )
    fun `the exemplars are read for the shown groups only`(
        args: String,
        shown: String,
    ) {
        aggregate(*args.split(' ').filter { it.isNotEmpty() }.toTypedArray())

        assertThat(metrics.exemplarReads.single()).containsExactlyInAnyOrderElementsOf(shown.split(','))
    }

    @Test
    fun `no shown row asks for no exemplar`() {
        val noFinite = AggregateGroup("odd", SpanBuckets.of(listOf("+Inf" to 5.0)), errorCount = 0.0)
        metrics.aggregate = Result.success(listOf(noFinite))

        aggregate()
        metrics.aggregate = Result.success(emptyList())
        aggregate()

        assertThat(metrics.exemplarReads).isEmpty()
    }

    @Test
    fun `no exemplar prints no footer command`() {
        metrics.aggregate = Result.success(listOf(WRITE))

        assertThat(aggregate()).doesNotContain("tracing get")
    }

    @Test
    fun `no span metrics prints the services that did send spans and succeeds`() {
        metrics.aggregate = Result.success(emptyList())
        metrics.services = Result.success(listOf(ServiceSpans("sysbench", 36, emptyList())))

        assertThat(aggregate()).isEqualTo(
            """
            |No span metrics for $SERVICE between $START and $END.
            |Services that sent spans between $START and $END (check the --service name):
            |  sysbench  36 spans
            |
            """.trimMargin(),
        )
    }

    /** A limit below 1 or above the 500 groups the exemplar retry can name in one GET is refused before Mimir is asked. */
    @ParameterizedTest(name = "--limit {0} is refused")
    @CsvSource(
        delimiter = '|',
        value = [
            "0 | --limit must be positive, not 0.",
            "-1 | --limit must be positive, not -1.",
            "501 | --limit 501 is above 500, the most groups tracing aggregate lists.",
            "2147483647 | --limit 2147483647 is above 500, the most groups tracing aggregate lists.",
        ],
    )
    fun `a limit out of range is refused and nothing is read`(
        refused: Int,
        message: String,
    ) {
        val printed =
            failingAggregate {
                service = SERVICE
                limit = refused
            }

        assertThat(printed).contains(message)
        assertThat(metrics.aggregateReads).isEmpty()
    }

    @Test
    fun `a limit of 500 is read`() {
        assertThat(rowKeys(aggregate("--limit", "500"))).containsExactly("read", "scan", "write")
    }

    @Test
    fun `the JSON is the tracing aggregate v1 schema`() {
        val printed = aggregate("--json")

        val golden = checkNotNull(javaClass.getResource("aggregate-v1.json")) { "golden file missing" }.readText()
        assertThat(printed).isEqualTo(golden)
    }

    @Test
    fun `the JSON key of the group with no value is null, apart from a real none value`() {
        val noValue = AggregateGroup(AggregateGroup.NO_VALUE, histogram(0.0, 5.0, 5.0, 5.0, 5.0, 5.0), errorCount = 0.0)
        val literal = AggregateGroup("(none)", histogram(0.0, 6.0, 6.0, 6.0, 6.0, 6.0), errorCount = 0.0)
        metrics.aggregate = Result.success(listOf(noValue, literal))

        val keys = aggregate("--json").lines().filter { it.trim().startsWith("\"key\"") }.map { it.trim() }

        assertThat(keys).containsExactlyInAnyOrder("\"key\": null,", "\"key\": \"(none)\",")
    }

    @Test
    fun `a group with spans but no finite bucket is named in the footer when others are readable`() {
        val noFinite = AggregateGroup("odd", SpanBuckets.of(listOf("+Inf" to 5.0)), errorCount = 0.0)
        metrics.aggregate = Result.success(listOf(WRITE, noFinite))

        val printed = aggregate()

        assertThat(rowKeys(printed)).containsExactly("write")
        assertThat(printed.trimEnd().lines().last()).isEqualTo("Groups left out: odd.")
        assertThat(aggregate("--json")).doesNotContain("odd")
    }

    @Test
    fun `limit caps the groups in the JSON too`() {
        val printed = aggregate("--json", "--limit", "1")

        assertThat(printed).contains("\"read\"").doesNotContain("\"scan\"").doesNotContain("\"write\"")
    }

    @Test
    fun `a Mimir failure names Mimir and the window and fails the command`() {
        metrics.aggregate = Result.failure(BackendReadException.BackendError("Mimir", "search", 503, "overloaded", "sum(x)"))

        assertThat(failingAggregate()).contains("Mimir span aggregate of $START to $END failed with status 503: overloaded")
    }

    @Test
    fun `a window under a minute prints the reader's refusal as the one line`() {
        val query = AggregateQuery("test-cluster-c1", SERVICE, TimeWindow.lastBefore(NOW, Duration.ofSeconds(30)))
        val refusal = MimirSpanMetricsReader(NeverAsked).aggregate(query)
        metrics.aggregate = refusal

        val printed =
            failingAggregate {
                service = SERVICE
                window.since = "30s"
            }

        val message = checkNotNull(refusal.exceptionOrNull()?.message)
        assertThat(message).startsWith("Span counts need a window of at least 1m")
        assertThat(printed.lines()).contains(message)
    }

    @Test
    fun `a telemetry-redirect cluster is refused and nothing is read`() {
        replaceCluster(InitConfig(target = AwsInitConfig(), telemetryRedirect = TelemetryRedirect.fromBaseHost("10.0.0.9")))

        assertThatThrownBy { TracingAggregate().apply { service = SERVICE }.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("telemetry-redirect")
        assertThat(metrics.aggregateReads).isEmpty()
    }

    /**
     * `delete` has the most error spans but a lower share than `scan`, and `upsert` ties `read` at 5%
     * with more error spans, so neither the share alone, the count alone, nor the key breaks the order.
     */
    @Test
    fun `the errors sort is by error share, then by error count`() {
        val upsert = AggregateGroup("upsert", histogram(0.0, 200.0, 200.0, 200.0, 200.0, 200.0), errorCount = 10.0)
        val delete = AggregateGroup("delete", histogram(0.0, 1000.0, 1000.0, 1000.0, 1000.0, 1000.0), errorCount = 40.0)
        metrics.aggregate = Result.success(listOf(WRITE, READ, SCAN, upsert, delete))

        val printed = aggregate("--sort", "errors")

        val keys = printed.lines().map { it.substringBefore(' ') }.filter { it in setOf("read", "write", "scan", "upsert", "delete") }
        assertThat(keys).containsExactly("scan", "upsert", "read", "delete", "write")
    }

    @Test
    fun `groups with spans but no finite bucket are named, not reported as no span metrics`() {
        val noFinite = AggregateGroup("odd", SpanBuckets.of(listOf("+Inf" to 5.0)), errorCount = 0.0)
        metrics.aggregate = Result.success(listOf(noFinite))

        val printed = aggregate()

        assertThat(printed).doesNotContain("No span metrics")
        assertThat(printed.trimEnd()).isEqualTo(
            "$SERVICE sent spans between $START and $END, but no group has a finite histogram bucket, " +
                "so none has a percentile. Groups left out: odd.",
        )
        assertThat(metrics.serviceReads).isEmpty()
    }

    @Test
    fun `a failed exemplar lookup reads differently from a failed bucket read`() {
        val mimirDown = BackendReadException.BackendError("Mimir", "search", 503, "overloaded", "m{}")
        metrics.exemplars = Result.failure(SpanExemplarLookupFailed(mimirDown))

        assertThat(failingAggregate()).contains("Mimir span exemplar lookup of $START to $END failed with status 503: overloaded")
    }

    @Test
    fun `a header with no bucket bound names no top bucket`() {
        val report =
            AggregateReport(
                TimeWindow(NOW.minusSeconds(3600), NOW),
                ZoneId.of("UTC"),
                SERVICE,
                SpanGrouping.OPERATION,
                AggregateSort.P99,
            )

        val header = report.render(emptyList(), 0, emptyList()).lines().take(2)

        assertThat(header).containsExactly("$SERVICE by operation, sorted by p99.", "Percentiles are read from histogram buckets.")
    }

    /** A Mimir that fails the test when asked, because a window under a minute is refused before any query. */
    private object NeverAsked : MimirQueryService {
        override fun query(
            promql: String,
            at: Instant?,
            timeout: Duration,
        ): Result<List<PromQueryResult>> = error("a window under a minute must not reach Mimir")

        override fun exemplars(
            selector: PromSelector,
            window: TimeWindow,
            timeout: Duration,
        ): Result<List<ExemplarSeries>> = error("a window under a minute must not reach Mimir")
    }
}
