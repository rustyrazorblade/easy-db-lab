package com.rustyrazorblade.easydblab.services.tracing.mimir

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.DefaultMimirQueryService
import com.rustyrazorblade.easydblab.services.ObservabilityHttp
import com.rustyrazorblade.easydblab.services.ObservabilityResponse
import com.rustyrazorblade.easydblab.services.RecordingObservabilityHttp
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.tracing.BucketQuery
import com.rustyrazorblade.easydblab.services.tracing.OperationSpans
import com.rustyrazorblade.easydblab.services.tracing.ServiceSpans
import com.rustyrazorblade.easydblab.services.tracing.SpanGrouping
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant

/** The PromQL [MimirSpanMetricsReader] sends through the real [DefaultMimirQueryService], and how it reads Mimir's answers. */
class MimirSpanMetricsReaderTest {
    private val window = TimeWindow(Instant.parse("2026-12-19T17:00:00Z"), Instant.parse("2026-12-19T18:00:00.250Z"))
    private val bucketQuery = BucketQuery(cluster = "lab-1", service = "cassandra-easy-stress", window = window)

    private fun reader(http: ObservabilityHttp) = MimirSpanMetricsReader(DefaultMimirQueryService(http))

    private fun params(call: RecordingObservabilityHttp.Call): Map<String, String> = params(call.path)

    private fun params(pathAndQuery: String): Map<String, String> =
        pathAndQuery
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

    /** An [ObservabilityHttp] that answers each GET from its decoded `query` parameter. */
    private inner class AnsweringObservabilityHttp(
        private val answer: (String) -> ObservabilityResponse,
    ) : ObservabilityHttp {
        override fun get(
            port: Int,
            pathAndQuery: String,
            timeout: Duration,
        ): ObservabilityResponse = answer(params(pathAndQuery).getValue("query"))

        override fun post(
            port: Int,
            path: String,
            body: String,
            contentType: String,
            timeout: Duration,
        ): ObservabilityResponse = error("the reader never posts")
    }

    /** An [ObservabilityHttp] whose every GET fails with [failure]. */
    private fun throwing(failure: IOException): ObservabilityHttp =
        object : ObservabilityHttp {
            override fun get(
                port: Int,
                pathAndQuery: String,
                timeout: Duration,
            ): ObservabilityResponse = throw failure

            override fun post(
                port: Int,
                path: String,
                body: String,
                contentType: String,
                timeout: Duration,
            ): ObservabilityResponse = error("the reader never posts")
        }

    @Test
    fun `services counts the +Inf bucket of every series of the cluster's collector over the window, at the window's end`() {
        val http = RecordingObservabilityHttp(vector())

        reader(http).services("lab-1", window).getOrThrow()

        val raw = """traces_spanmetrics_duration_milliseconds_bucket{cluster="lab-1", source="", le="+Inf"}"""
        val call = http.calls.single()
        assertThat(params(call))
            .containsEntry(
                "query",
                "sum by (service_name, span_name) ((last_over_time($raw[3600250ms]) unless " +
                    "last_over_time($raw[60s] offset 3600250ms)) or increase($raw[3600250ms])) > 0",
            ).containsEntry("time", "1797703200.250")
        assertThat(call.timeout).isEqualTo(Constants.Tracing.METRICS_TIMEOUT)
    }

    /**
     * Issue 1377: in one burst, the connector's first flush writes a new calls series as 0 and the
     * histogram series at its count. This Mimir holds exactly that flush and answers each query as
     * Mimir would after its `> 0`: the `+Inf` bucket gives the spans, the calls counter gives no
     * series.
     */
    @Test
    fun `services lists a service whose only flush has the calls counter at 0 and the spans in the histogram`() {
        val burst = mapOf("service_name" to "qa-slow", "span_name" to "slow-op")
        val http =
            AnsweringObservabilityHttp { query ->
                when {
                    """traces_spanmetrics_duration_milliseconds_bucket{cluster="lab-1", source="", le="+Inf"}""" in query ->
                        vector(burst to "100")
                    else -> vector()
                }
            }

        val services = reader(http).services("lab-1", window).getOrThrow()

        assertThat(services).containsExactly(ServiceSpans("qa-slow", 100, listOf(OperationSpans("slow-op", 100))))
    }

    @Test
    fun `services groups operations under their service, rounds the counts, and lists the busiest first`() {
        val http =
            RecordingObservabilityHttp(
                vector(
                    mapOf("service_name" to "neo4j", "span_name" to "MATCH") to "40.4",
                    mapOf("service_name" to "stress", "span_name" to "write") to "30.6",
                    mapOf("service_name" to "stress", "span_name" to "read") to "50",
                    mapOf("service_name" to "neo4j", "span_name" to "CREATE") to "2",
                ),
            )

        val services = reader(http).services("lab-1", window).getOrThrow()

        assertThat(services).containsExactly(
            ServiceSpans("stress", 81, listOf(OperationSpans("read", 50), OperationSpans("write", 31))),
            ServiceSpans("neo4j", 42, listOf(OperationSpans("MATCH", 40), OperationSpans("CREATE", 2))),
        )
    }

    @Test
    fun `buckets selects the service's series with windowCount and sums them by bound`() {
        val http = RecordingObservabilityHttp(vector())

        reader(http).buckets(bucketQuery).getOrThrow()

        val raw =
            """traces_spanmetrics_duration_milliseconds_bucket{cluster="lab-1", source="", service_name="cassandra-easy-stress"}"""
        val call = http.calls.single()
        assertThat(params(call))
            .containsEntry(
                "query",
                "sum by (le) ((last_over_time($raw[3600250ms]) unless " +
                    "last_over_time($raw[60s] offset 3600250ms)) or increase($raw[3600250ms])) > 0",
            ).containsEntry("time", "1797703200.250")
        assertThat(call.timeout).isEqualTo(Constants.Tracing.METRICS_TIMEOUT)
    }

    @Test
    fun `the operation and host narrow the bucket selector only when set, and by splits the sum`() {
        val http = RecordingObservabilityHttp(vector(), vector(), vector())
        val reader = reader(http)

        reader.buckets(bucketQuery.copy(operation = "write")).getOrThrow()
        reader.buckets(bucketQuery.copy(host = "app1", by = SpanGrouping.OPERATION)).getOrThrow()
        reader.buckets(bucketQuery.copy(operation = "write", host = "app1", by = SpanGrouping.HOST)).getOrThrow()

        val queries = http.calls.map { params(it).getValue("query") }
        assertThat(queries[0]).contains("""service_name="cassandra-easy-stress", span_name="write"}""").doesNotContain("host_name")
        assertThat(queries[1])
            .startsWith("sum by (le, span_name) (")
            .contains("""service_name="cassandra-easy-stress", host_name="app1"}""")
            .doesNotContain("span_name=")
        assertThat(queries[2])
            .startsWith("sum by (le, host_name) (")
            .contains("""span_name="write", host_name="app1"}""")
    }

    @Test
    fun `buckets read one histogram, or one per group, and none when the window holds no span`() {
        val http =
            RecordingObservabilityHttp(
                vector(mapOf("le" to "+Inf") to "9", mapOf("le" to "10") to "4"),
                vector(
                    mapOf("le" to "+Inf", "host_name" to "app2") to "5",
                    mapOf("le" to "+Inf", "host_name" to "app1") to "3",
                    mapOf("le" to "10", "host_name" to "app1") to "1",
                ),
                vector(),
            )
        val reader = reader(http)

        val one = reader.buckets(bucketQuery).getOrThrow()
        val byHost = reader.buckets(bucketQuery.copy(by = SpanGrouping.HOST)).getOrThrow()
        val none = reader.buckets(bucketQuery).getOrThrow()

        assertThat(one.map { it.group to it.count }).containsExactly(null to 9.0)
        assertThat(one.single().countAtOrAbove(10.0)).isEqualTo(9.0)
        assertThat(byHost.map { it.group to it.count }).containsExactly("app1" to 3.0, "app2" to 5.0)
        assertThat(none).isEmpty()
    }

    @Test
    fun `a window under a minute is refused without asking Mimir`() {
        val http = RecordingObservabilityHttp()
        val short = TimeWindow.lastBefore(window.end, Duration.ofSeconds(59))

        val services = reader(http).services("lab-1", short)
        val buckets = reader(http).buckets(bucketQuery.copy(window = short))

        assertThat(services.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("at least 1m")
        assertThat(buckets.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("at least 1m")
        assertThat(http.calls).isEmpty()
    }

    @Test
    fun `an error status names Mimir, its first line and the PromQL sent`() {
        val http =
            RecordingObservabilityHttp(
                ObservabilityResponse(422, """{"status":"error","errorType":"execution","error":"too many samples"}"""),
            )

        val failure = reader(http).services("lab-1", window).exceptionOrNull()

        assertThat(failure).isInstanceOfSatisfying(TraceSearchException.BackendError::class.java) {
            assertThat(it.backend).isEqualTo("Mimir")
            assertThat(it.status).isEqualTo(422)
            assertThat(it.firstLine).contains("too many samples")
            assertThat(it.query).isEqualTo(params(http.calls.single()).getValue("query"))
        }
    }

    @Test
    fun `a timeout on either side is a Mimir timeout`() {
        val gateway = reader(RecordingObservabilityHttp(ObservabilityResponse(504, "upstream timed out")))
        val querier =
            reader(
                RecordingObservabilityHttp(
                    ObservabilityResponse(503, """{"status":"error","errorType":"timeout","error":"query timed out"}"""),
                ),
            )
        val socket = reader(throwing(SocketTimeoutException("read timed out")))

        listOf(
            gateway.services("lab-1", window),
            querier.buckets(bucketQuery),
            socket.services("lab-1", window),
        ).forEach { result ->
            assertThat(result.exceptionOrNull()).isInstanceOfSatisfying(TraceSearchException.TimedOut::class.java) {
                assertThat(it.backend).isEqualTo("Mimir")
            }
        }
    }

    @Test
    fun `a body that is not a query result and a failed connection name Mimir`() {
        val unreadable = reader(RecordingObservabilityHttp(ObservabilityResponse(200, "<html>proxy</html>"))).services("lab-1", window)
        val unreachable = reader(throwing(ConnectException("Connection refused"))).services("lab-1", window)

        assertThat(unreadable.exceptionOrNull()).isInstanceOfSatisfying(TraceSearchException.BadResponse::class.java) {
            assertThat(it.backend).isEqualTo("Mimir")
            assertThat(it.firstLine).isEqualTo("<html>proxy</html>")
        }
        assertThat(unreachable.exceptionOrNull()).isInstanceOfSatisfying(TraceSearchException.Unreachable::class.java) {
            assertThat(it.backend).isEqualTo("Mimir")
        }
    }

    @Test
    fun `an interrupted read is thrown with the interrupt flag set, not returned as a result`() {
        val reader = reader(throwing(InterruptedIOException("interrupted")))

        try {
            assertThatThrownBy { reader.services("lab-1", window) }.isInstanceOf(InterruptedIOException::class.java)
            assertThat(Thread.currentThread().isInterrupted).isTrue()
        } finally {
            Thread.interrupted()
        }
    }
}
