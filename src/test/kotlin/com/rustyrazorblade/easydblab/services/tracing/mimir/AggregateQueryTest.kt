package com.rustyrazorblade.easydblab.services.tracing.mimir

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.DefaultMimirQueryService
import com.rustyrazorblade.easydblab.services.ObservabilityResponse
import com.rustyrazorblade.easydblab.services.RecordingObservabilityHttp
import com.rustyrazorblade.easydblab.services.tracing.AggregateGroup
import com.rustyrazorblade.easydblab.services.tracing.AggregateQuery
import com.rustyrazorblade.easydblab.services.tracing.SpanDuration
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplar
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplarLookupFailed
import com.rustyrazorblade.easydblab.services.tracing.SpanGrouping
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.entry
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import kotlin.math.nextUp

/**
 * The Mimir calls of [MimirSpanMetricsReader.aggregate] and [MimirSpanMetricsReader.exemplars],
 * through the real [DefaultMimirQueryService]: the PromQL and exemplar selectors they send, and how
 * they read the answers into groups and exemplars.
 */
class AggregateQueryTest {
    private val window = TimeWindow(Instant.parse("2026-12-19T17:00:00Z"), Instant.parse("2026-12-19T18:00:00.250Z"))
    private val query = AggregateQuery(cluster = "lab-1", service = "stress", window = window)
    private val bucketMetric = "traces_spanmetrics_duration_milliseconds_bucket"

    private fun params(call: RecordingObservabilityHttp.Call): Map<String, String> =
        call.path
            .substringAfter('?')
            .split('&')
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), StandardCharsets.UTF_8) }

    private fun vector(vararg series: Pair<Map<String, String>, String>): ObservabilityResponse =
        ObservabilityResponse(
            200,
            series.joinToString(
                prefix = """{"status":"success","data":{"resultType":"vector","result":[""",
                postfix = "]}}",
            ) { (labels, value) ->
                val metric = labels.entries.joinToString(",") { (key, label) -> "\"$key\":\"$label\"" }
                """{"metric":{$metric},"value":[1797703200.25,"$value"]}"""
            },
        )

    /** A `query_exemplars` answer: per series its labels and its exemplars as (trace ID, value in ms). */
    private fun exemplars(vararg series: Pair<Map<String, String>, List<Pair<String, Int>>>): ObservabilityResponse =
        ObservabilityResponse(
            200,
            series.joinToString(prefix = """{"status":"success","data":[""", postfix = "]}") { (labels, found) ->
                val seriesLabels = labels.entries.joinToString(",") { (key, label) -> "\"$key\":\"$label\"" }
                val items =
                    found.joinToString(",") { (id, value) ->
                        """{"labels":{"trace_id":"$id"},"value":"$value","timestamp":1797703100.5}"""
                    }
                """{"seriesLabels":{$seriesLabels},"exemplars":[$items]}"""
            },
        )

    private fun reader(http: RecordingObservabilityHttp) = MimirSpanMetricsReader(DefaultMimirQueryService(http))

    /** The groups of [q], then the exemplars of every one of them, as `tracing aggregate` reads them when all are shown. */
    private fun readAll(
        http: RecordingObservabilityHttp,
        q: AggregateQuery = query,
    ): Pair<List<AggregateGroup>, Map<String, SpanExemplar>> {
        val reader = reader(http)
        val groups = reader.aggregate(q).getOrThrow()
        return groups to reader.exemplars(q, groups).getOrThrow()
    }

    private fun id(digit: Char) = digit.toString().repeat(32)

    private fun bucket(
        le: String,
        status: String = "STATUS_CODE_UNSET",
        extra: Map<String, String> = emptyMap(),
    ) = mapOf("le" to le, "status_code" to status) + extra

    /**
     * Two operations: `read` (4 spans up to 1 ms, 8 more up to 5 ms, 2 of the 12 in error) and
     * `write` (1 span up to 5 ms, 2 above 10 s, with no span in the 10000 ms bucket of its own).
     */
    private fun twoOperations() =
        vector(
            bucket("1", extra = mapOf("span_name" to "read")) to "4",
            bucket("5", extra = mapOf("span_name" to "read")) to "10",
            bucket("+Inf", extra = mapOf("span_name" to "read")) to "10",
            bucket("5", "STATUS_CODE_ERROR", mapOf("span_name" to "read")) to "2",
            bucket("+Inf", "STATUS_CODE_ERROR", mapOf("span_name" to "read")) to "2",
            bucket("5", extra = mapOf("span_name" to "write")) to "1",
            bucket("10000", extra = mapOf("span_name" to "write")) to "1",
            bucket("+Inf", extra = mapOf("span_name" to "write")) to "3",
        )

    @ParameterizedTest(name = "--by {0} groups by {1}")
    @CsvSource(
        "operation, span_name",
        "method, http_method",
        "route, http_route",
        "http-status, http_status_code",
        "db-system, db_system",
        "host, host_name",
    )
    fun `each grouping sums the buckets by its label and the status`(
        option: String,
        label: String,
    ) {
        val http = RecordingObservabilityHttp(vector())
        val by = SpanGrouping.entries.single { it.option == option }

        reader(http).aggregate(query.copy(by = by)).getOrThrow()

        assertThat(params(http.calls.single()).getValue("query")).startsWith("sum by (le, status_code, $label) (")
    }

    @Test
    fun `grouping by status lists the status label once`() {
        val http = RecordingObservabilityHttp(vector())

        reader(http).aggregate(query.copy(by = SpanGrouping.STATUS)).getOrThrow()

        assertThat(params(http.calls.single()).getValue("query")).startsWith("sum by (le, status_code) (")
    }

    @Test
    fun `the bucket query is scoped to the cluster, the service and the collector, counted over the window at its end`() {
        val http = RecordingObservabilityHttp(vector())

        reader(http).aggregate(query).getOrThrow()

        val raw = """$bucketMetric{cluster="lab-1", source="", service_name="stress"}"""
        val call = http.calls.single()
        assertThat(params(call))
            .containsEntry(
                "query",
                "sum by (le, status_code, span_name) ((last_over_time($raw[3600250ms]) unless " +
                    "last_over_time($raw[60s] offset 3600250ms)) or increase($raw[3600250ms]))",
            ).containsEntry("time", "1797703200.250")
        assertThat(call.timeout).isEqualTo(Constants.Tracing.METRICS_TIMEOUT)
    }

    @Test
    fun `a quote in the service name is escaped`() {
        val http = RecordingObservabilityHttp(vector())

        reader(http).aggregate(query.copy(service = "a\"b")).getOrThrow()

        assertThat(params(http.calls.single()).getValue("query")).contains("""service_name="a\"b"}""")
    }

    @Test
    fun `a window with no span gives no group`() {
        val http = RecordingObservabilityHttp(vector())

        assertThat(reader(http).aggregate(query).getOrThrow()).isEmpty()
    }

    @Test
    fun `the aggregate is the one bucket query, with no exemplar call`() {
        val http = RecordingObservabilityHttp(twoOperations())

        reader(http).aggregate(query).getOrThrow()

        assertThat(http.calls).hasSize(1)
    }

    @Test
    fun `the exemplars of no group ask Mimir nothing`() {
        val http = RecordingObservabilityHttp()

        assertThat(reader(http).exemplars(query, emptyList()).getOrThrow()).isEmpty()
        assertThat(http.calls).isEmpty()
    }

    /**
     * `tracing aggregate` asks for the shown groups only. Here only `read` is asked for: neither call
     * names `write` (its `+Inf` bucket is not in the first call's filter, nor its key in the retry's),
     * and `write`'s exemplars in Mimir's answers are not returned.
     */
    @Test
    fun `only the groups asked for are named in either exemplar call or returned`() {
        val http =
            RecordingObservabilityHttp(
                twoOperations(),
                exemplars(bucket("+Inf", extra = mapOf("span_name" to "write")) to listOf(id('b') to 12000)),
                exemplars(
                    bucket("1", extra = mapOf("span_name" to "read")) to listOf(id('a') to 1),
                    bucket("1", extra = mapOf("span_name" to "write")) to listOf(id('c') to 1),
                ),
            )
        val reader = reader(http)
        val read = reader.aggregate(query).getOrThrow().filter { it.key == "read" }

        val exemplars = reader.exemplars(query, read).getOrThrow()

        assertThat(params(http.calls[1]).getValue("query")).endsWith("""le=~"1|5"}""")
        assertThat(params(http.calls[2]).getValue("query")).endsWith("""span_name=~"read"}""")
        assertThat(exemplars.mapValues { it.value.traceId }).containsExactly(entry("read", id('a')))
    }

    @Test
    fun `the exemplar filter matches the le strings of the bucket query literally`() {
        val http =
            RecordingObservabilityHttp(
                vector(
                    bucket("1.4", extra = mapOf("span_name" to "scan")) to "2",
                    bucket("+Inf", extra = mapOf("span_name" to "scan")) to "5",
                ),
                exemplars(bucket("+Inf", extra = mapOf("span_name" to "scan")) to listOf(id('a') to 12000)),
            )

        readAll(http)

        assertThat(params(http.calls[1]).getValue("query")).endsWith("""le=~"1\\.4|\\+Inf"}""")
    }

    @Test
    fun `a group is its histogram summed over status, with the error spans counted from the error series`() {
        val http =
            RecordingObservabilityHttp(
                twoOperations(),
                exemplars(
                    bucket("5", extra = mapOf("span_name" to "read")) to listOf(id('a') to 4),
                    bucket("+Inf", extra = mapOf("span_name" to "write")) to listOf(id('b') to 12000),
                ),
            )

        val groups = reader(http).aggregate(query).getOrThrow()

        assertThat(groups.map { it.key }).containsExactly("read", "write")
        val read = groups.first()
        assertThat(read.buckets.buckets.map { it.le to it.cumulative }).containsExactly("1" to 4.0, "5" to 12.0, "+Inf" to 12.0)
        assertThat(read.errorCount).isEqualTo(2.0)
        assertThat(groups.last().errorCount).isEqualTo(0.0)
        assertThat(groups.last().buckets.count).isEqualTo(3.0)
    }

    @Test
    fun `the exemplar call names the window and filters to each group's two largest non-empty buckets`() {
        val http =
            RecordingObservabilityHttp(
                twoOperations(),
                exemplars(
                    bucket("5", extra = mapOf("span_name" to "read")) to listOf(id('a') to 4),
                    bucket("+Inf", extra = mapOf("span_name" to "write")) to listOf(id('b') to 12000),
                ),
            )

        readAll(http)

        val call = http.calls[1]
        assertThat(call.path).startsWith("/prometheus/api/v1/query_exemplars?")
        assertThat(params(call))
            .containsEntry("start", "1797699600.000")
            .containsEntry("end", "1797703200.250")
            .containsEntry(
                "query",
                """$bucketMetric{cluster="lab-1", source="", service_name="stress", le=~"1|5|\\+Inf"}""",
            )
        assertThat(call.timeout).isEqualTo(Constants.Tracing.METRICS_TIMEOUT)
    }

    @Test
    fun `a group with no exemplar in its top buckets is asked once more, alone and without the bucket filter`() {
        val http =
            RecordingObservabilityHttp(
                twoOperations(),
                exemplars(bucket("5", extra = mapOf("span_name" to "read")) to listOf(id('a') to 4)),
                exemplars(bucket("1", extra = mapOf("span_name" to "write")) to listOf(id('c') to 2)),
            )

        val (groups, exemplars) = readAll(http)

        assertThat(http.calls).hasSize(3)
        val retry = params(http.calls[2])
        assertThat(retry.getValue("query"))
            .isEqualTo("""$bucketMetric{cluster="lab-1", source="", service_name="stress", span_name=~"write"}""")
        assertThat(retry).containsEntry("start", "1797699600.000").containsEntry("end", "1797703200.250")
        assertThat(groups.map { it.key to exemplars[it.key]?.traceId }).containsExactly("read" to id('a'), "write" to id('c'))
    }

    /**
     * `slow`'s top buckets are 800 and 1000 and `fast`'s are 2 and 4, so the first call asks for all
     * four. `slow`'s one exemplar there is on its own `le="2"`, a low bucket of `slow` that is a top
     * bucket of `fast` only: it is not taken, and `slow` is asked again and takes the retry's.
     */
    @Test
    fun `an exemplar on another group's top bucket is not taken, so the group is retried`() {
        val http =
            RecordingObservabilityHttp(
                vector(
                    bucket("2", extra = mapOf("span_name" to "slow")) to "1",
                    bucket("4", extra = mapOf("span_name" to "slow")) to "1",
                    bucket("800", extra = mapOf("span_name" to "slow")) to "2",
                    bucket("1000", extra = mapOf("span_name" to "slow")) to "3",
                    bucket("+Inf", extra = mapOf("span_name" to "slow")) to "3",
                    bucket("2", extra = mapOf("span_name" to "fast")) to "2",
                    bucket("4", extra = mapOf("span_name" to "fast")) to "3",
                    bucket("800", extra = mapOf("span_name" to "fast")) to "3",
                    bucket("1000", extra = mapOf("span_name" to "fast")) to "3",
                    bucket("+Inf", extra = mapOf("span_name" to "fast")) to "3",
                ),
                exemplars(
                    bucket("2", extra = mapOf("span_name" to "slow")) to listOf(id('a') to 1),
                    bucket("4", extra = mapOf("span_name" to "fast")) to listOf(id('b') to 3),
                ),
                exemplars(bucket("800", extra = mapOf("span_name" to "slow")) to listOf(id('c') to 700)),
            )

        val (_, exemplars) = readAll(http)

        assertThat(http.calls).hasSize(3)
        assertThat(params(http.calls[2]).getValue("query")).contains("""span_name=~"slow"""")
        assertThat(exemplars.mapValues { it.value.traceId }).containsOnly(entry("slow", id('c')), entry("fast", id('b')))
    }

    @Test
    fun `no retry when every group has an exemplar`() {
        val http =
            RecordingObservabilityHttp(
                twoOperations(),
                exemplars(
                    bucket("5", extra = mapOf("span_name" to "read")) to listOf(id('a') to 4),
                    bucket("+Inf", extra = mapOf("span_name" to "write")) to listOf(id('b') to 12000),
                ),
            )

        readAll(http)

        assertThat(http.calls).hasSize(2)
    }

    @Test
    fun `a group still without an exemplar after the retry has none`() {
        val http = RecordingObservabilityHttp(twoOperations(), exemplars(), exemplars())

        val (_, exemplars) = readAll(http)

        assertThat(http.calls).hasSize(3)
        assertThat(params(http.calls[2]).getValue("query")).contains("""span_name=~"read|write"""")
        assertThat(exemplars).isEmpty()
    }

    @Test
    fun `spans without the label form the none group, which the retry matches by the empty value`() {
        val http =
            RecordingObservabilityHttp(
                vector(bucket("+Inf", extra = mapOf("http_route" to "/a")) to "2", bucket("+Inf") to "5"),
                exemplars(),
                exemplars(),
            )

        val (groups, _) = readAll(http, query.copy(by = SpanGrouping.ROUTE))

        assertThat(groups.map { it.key to it.buckets.count }).containsExactly(AggregateGroup.NO_VALUE to 5.0, "/a" to 2.0)
        assertThat(params(http.calls[2]).getValue("query")).endsWith("""http_route=~"/a|"}""")
    }

    @Test
    fun `a label value that is literally none stays apart from the group with no label`() {
        val http =
            RecordingObservabilityHttp(
                vector(bucket("+Inf", extra = mapOf("http_route" to "(none)")) to "2", bucket("+Inf") to "5"),
                exemplars(),
                exemplars(),
            )

        val (groups, _) = readAll(http, query.copy(by = SpanGrouping.ROUTE))

        assertThat(groups.map { it.key to it.buckets.count }).containsExactly(AggregateGroup.NO_VALUE to 5.0, "(none)" to 2.0)
        assertThat(params(http.calls[2]).getValue("query")).endsWith("""http_route=~"\\(none\\)|"}""")
    }

    @Test
    fun `only the none group missing is matched with an empty value`() {
        val http =
            RecordingObservabilityHttp(
                vector(bucket("+Inf", extra = mapOf("http_route" to "/a")) to "2", bucket("+Inf") to "5"),
                exemplars(bucket("+Inf", extra = mapOf("http_route" to "/a")) to listOf(id('a') to 9)),
                exemplars(),
            )

        readAll(http, query.copy(by = SpanGrouping.ROUTE))

        assertThat(params(http.calls[2]).getValue("query")).endsWith("""http_route=""}""")
    }

    @Test
    fun `a Mimir failure of the exemplar call is the exemplar lookup failing, naming Mimir`() {
        val http = RecordingObservabilityHttp(twoOperations(), ObservabilityResponse(500, "boom"))
        val reader = reader(http)

        val failure = reader.exemplars(query, reader.aggregate(query).getOrThrow()).exceptionOrNull()

        assertThat(failure).isInstanceOf(SpanExemplarLookupFailed::class.java)
        assertThat(failure?.cause).isInstanceOf(BackendReadException::class.java)
    }

    @Test
    fun `a Mimir failure of the bucket call is the failure naming Mimir, not the exemplar lookup`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(500, "boom"))

        val failure = reader(http).aggregate(query).exceptionOrNull()

        assertThat(failure).isInstanceOf(BackendReadException::class.java)
    }

    @Test
    fun `the exemplar call leaves out a group's buckets below its two largest non-empty ones`() {
        val http =
            RecordingObservabilityHttp(
                vector(
                    bucket("1", extra = mapOf("span_name" to "scan")) to "2",
                    bucket("5", extra = mapOf("span_name" to "scan")) to "4",
                    bucket("10", extra = mapOf("span_name" to "scan")) to "6",
                    bucket("+Inf", extra = mapOf("span_name" to "scan")) to "6",
                ),
                exemplars(bucket("10", extra = mapOf("span_name" to "scan")) to listOf(id('a') to 8)),
            )

        readAll(http)

        assertThat(params(http.calls[1]).getValue("query")).endsWith("""le=~"5|10"}""")
    }

    @Test
    fun `a plus Inf count a float drift above the top bucket is no bucket to ask for exemplars`() {
        val http =
            RecordingObservabilityHttp(
                vector(
                    bucket("1", extra = mapOf("span_name" to "scan")) to "0.3",
                    bucket("5", extra = mapOf("span_name" to "scan")) to "0.6",
                    bucket("+Inf", extra = mapOf("span_name" to "scan")) to 0.6.nextUp().toString(),
                ),
                exemplars(bucket("5", extra = mapOf("span_name" to "scan")) to listOf(id('a') to 4)),
            )

        val group = readAll(http).first.single()

        assertThat(params(http.calls[1]).getValue("query")).endsWith("""le=~"1|5"}""")
        assertThat(group.buckets.maxBucket).isEqualTo(SpanDuration.Within(5.0))
    }

    /**
     * The statuses of one bucket are added in the order of the status, so the same answer with its
     * series in another order gives the same float sums (0.1 + 0.2 + 0.3 depends on the order).
     */
    @Test
    fun `the buckets are the same whatever order Mimir sends the statuses in`() {
        val statuses = listOf("STATUS_CODE_OK" to "0.1", "STATUS_CODE_UNSET" to "0.2", "STATUS_CODE_ERROR" to "0.3")

        fun answer(order: List<Pair<String, String>>) =
            vector(
                *listOf("5", "+Inf")
                    .flatMap { le -> order.map { (status, value) -> bucket(le, status, mapOf("span_name" to "scan")) to value } }
                    .toTypedArray(),
            )

        val sums =
            listOf(statuses, statuses.reversed()).map { order ->
                reader(RecordingObservabilityHttp(answer(order), exemplars(), exemplars()))
                    .aggregate(query)
                    .getOrThrow()
                    .single()
                    .buckets.buckets
                    .map { it.cumulative }
            }

        assertThat(sums[0]).isEqualTo(sums[1])
    }

    @Test
    fun `a window under a minute is refused without asking Mimir`() {
        val http = RecordingObservabilityHttp()

        val result = reader(http).aggregate(query.copy(window = TimeWindow.lastBefore(window.end, Duration.ofSeconds(59))))

        assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(http.calls).isEmpty()
    }
}
