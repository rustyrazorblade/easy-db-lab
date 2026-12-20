package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.ObservabilityHttp
import com.rustyrazorblade.easydblab.services.ObservabilityResponse
import com.rustyrazorblade.easydblab.services.RecordingObservabilityHttp
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceLookup
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** The `/api/search` request [TempoTraceQueryService] sends, and how it reads Tempo's answers. */
class TempoTraceQueryServiceTest {
    private val window =
        TimeWindow(Instant.parse("2026-12-19T17:04:05.750Z"), Instant.parse("2026-12-19T17:14:05.250Z"))
    private val filter = TraceCriteria.Filter(cluster = "lab-1", service = "cassandra")
    private val now = Instant.parse("2026-12-19T18:00:00.400Z")

    private fun service(http: ObservabilityHttp) = TempoTraceQueryService(http, Clock.fixed(now, ZoneOffset.UTC))

    private fun request(
        criteria: TraceCriteria = filter,
        order: TraceOrder = TraceOrder.RECENT,
        searchWindow: TimeWindow = window,
    ) = TraceSearchRequest(criteria, searchWindow, limit = 7, order = order)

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
            ): ObservabilityResponse = error("the search never posts")
        }

    private fun params(call: RecordingObservabilityHttp.Call): Map<String, String> =
        call.path
            .substringAfter('?')
            .split('&')
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), StandardCharsets.UTF_8) }

    @Test
    fun `the search goes to Tempo's search path with the rendered query, limit and spans per spanset`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, """{"traces":[]}"""))

        service(http).search(request()).getOrThrow()

        val call = http.calls.single()
        assertThat(call.method).isEqualTo("GET")
        assertThat(call.port).isEqualTo(3200)
        assertThat(call.path).startsWith("/api/search?")
        assertThat(params(call))
            .containsEntry("q", TraceQl.render(filter, TraceOrder.RECENT))
            .containsEntry("limit", "7")
            .containsEntry("spss", "3")
    }

    @Test
    fun `start is rounded down and end up, in whole seconds`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        service(http).search(request()).getOrThrow()

        assertThat(params(http.calls.single()))
            .containsEntry("start", Instant.parse("2026-12-19T17:04:05Z").epochSecond.toString())
            .containsEntry("end", Instant.parse("2026-12-19T17:14:06Z").epochSecond.toString())
    }

    @Test
    fun `a window inside one second still has two different ends, and a whole-second end is kept`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"), ObservabilityResponse(200, "{}"))
        val service = service(http)
        val second = Instant.parse("2026-12-19T17:00:00Z")

        service.search(request(searchWindow = TimeWindow(second.plusMillis(100), second.plusMillis(200)))).getOrThrow()
        service.search(request(searchWindow = TimeWindow(second.minusSeconds(60), second))).getOrThrow()

        val (short, whole) = http.calls.map(::params)
        assertThat(short["start"]).isEqualTo(second.epochSecond.toString())
        assertThat(short["end"]).isEqualTo((second.epochSecond + 1).toString())
        assertThat(whole["end"]).isEqualTo(second.epochSecond.toString())
    }

    @Test
    fun `a window that starts in the current second or later finds nothing and asks Tempo nothing`() {
        // Tempo moves a search end past now back to now, so such a window would reach it as start == end (a 400)
        // or, for a start in the future, be widened to its query_backend_after default.
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"), ObservabilityResponse(200, "{}"))
        val sameSecond = TimeWindow(now.minusMillis(300), now.plus(Duration.ofMinutes(10)))
        val future = TimeWindow(now.plus(Duration.ofMinutes(5)), now.plus(Duration.ofHours(1)))

        val results = listOf(sameSecond, future).map { service(http).search(request(searchWindow = it)).getOrThrow() }

        assertThat(results).allSatisfy { assertThat(it.traces).isEmpty() }
        assertThat(http.calls).isEmpty()
    }

    @Test
    fun `a window that starts in the second before now is sent to Tempo`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        service(http).search(request(searchWindow = TimeWindow(now.minusMillis(500), now.plus(Duration.ofMinutes(10))))).getOrThrow()

        assertThat(params(http.calls.single())).containsEntry("start", (now.epochSecond - 1).toString())
    }

    @Test
    fun `the search waits the tracing search timeout`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        service(http).search(request()).getOrThrow()

        assertThat(http.calls.single().timeout).isEqualTo(Duration.ofSeconds(130))
    }

    @Test
    fun `the search waits the time its request gives`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        service(http).search(request().copy(timeout = Duration.ofSeconds(41))).getOrThrow()

        assertThat(http.calls.single().timeout).isEqualTo(Duration.ofSeconds(41))
    }

    @Test
    fun `a native query is sent exactly as typed, with no cluster scope and no hint`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))
        val query = """{ resource.service.name = "qa-synthetic" }"""

        service(http).search(request(TraceCriteria.Native(query))).getOrThrow()

        assertThat(params(http.calls.single())).containsEntry("q", query)
    }

    @Test
    fun `the answer is decoded into summaries`() {
        val body =
            """{"traces":[{"traceID":"abc","rootServiceName":"svc","rootTraceName":"op","startTimeUnixNano":"1000",""" +
                """"durationMs":3}],"metrics":{"inspectedBytes":"99"}}"""
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, body))

        val result = service(http).search(request()).getOrThrow()

        assertThat(result.inspectedBytes).isEqualTo(99L)
        assertThat(result.traces.single().traceId).isEqualTo("abc".padStart(32, '0'))
        assertThat(result.traces.single().duration).isEqualTo(Duration.ofMillis(3))
    }

    @Test
    fun `an error status fails naming Tempo, the status and the first line of the body`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(400, "range specified by start and end exceeds 168h0m0s\nmore"))

        val failure = service(http).search(request()).exceptionOrNull()

        assertThat(failure).isInstanceOf(TraceSearchException.BackendError::class.java)
        val error = failure as TraceSearchException.BackendError
        assertThat(error.backend).isEqualTo("Tempo")
        assertThat(error.status).isEqualTo(400)
        assertThat(error.firstLine).isEqualTo("range specified by start and end exceeds 168h0m0s")
        assertThat(error.query).isEqualTo(TraceQl.render(filter, TraceOrder.RECENT))
    }

    @Test
    fun `a 200 whose body is not a search result fails naming Tempo and the body's first line`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "<html>proxy error</html>\nmore"))

        val failure = service(http).search(request()).exceptionOrNull()

        assertThat(failure).isInstanceOf(TraceSearchException.BadResponse::class.java)
        val error = failure as TraceSearchException.BadResponse
        assertThat(error.backend).isEqualTo("Tempo")
        assertThat(error.status).isEqualTo(200)
        assertThat(error.firstLine).isEqualTo("<html>proxy error</html>")
    }

    @Test
    fun `a connection that fails is an unreachable Tempo`() {
        val failure = service(throwing(ConnectException("Connection refused"))).search(request()).exceptionOrNull()

        assertThat(failure)
            .isInstanceOf(TraceSearchException.Unreachable::class.java)
            .hasMessage("Could not reach Tempo: Connection refused")
    }

    @Test
    fun `an interrupted search propagates and keeps the interrupt flag, not reported as an unreachable Tempo`() {
        try {
            assertThatThrownBy { service(throwing(InterruptedIOException("interrupted"))).search(request()) }
                .isExactlyInstanceOf(InterruptedIOException::class.java)
            assertThat(Thread.currentThread().isInterrupted).isTrue()
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `a query that cannot be rendered is thrown, not shown as a Tempo failure`() {
        val tooLong = TraceCriteria.Filter(cluster = "lab-1", service = "cassandra", minDuration = Duration.ofSeconds(Long.MAX_VALUE))

        assertThatThrownBy { service(RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))).search(request(tooLong)) }
            .isInstanceOf(ArithmeticException::class.java)
    }

    @Test
    fun `a gateway timeout from Tempo is a timed-out search`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(504, "context deadline exceeded"))

        assertThat(service(http).search(request()).exceptionOrNull())
            .isInstanceOf(TraceSearchException.TimedOut::class.java)
    }

    @Test
    fun `a search our side stops waiting for is a timed-out search`() {
        val failure = service(throwing(SocketTimeoutException("timeout"))).search(request()).exceptionOrNull()

        assertThat(failure).isInstanceOf(TraceSearchException.TimedOut::class.java).hasCauseInstanceOf(SocketTimeoutException::class.java)
    }

    private val traceId = "0000abcdef0123456789abcdef012345"

    private val traceBody =
        checkNotNull(javaClass.getResource("trace-response.json")) { "trace-response.json is missing" }.readText()

    /** The fixture trace's root span starts here; its spans end within 50 ms of it. */
    private val traceStart = Instant.EPOCH.plusNanos(1_797_747_099_787_895_775L)

    private val traceWindow = TimeWindow(traceStart.minusSeconds(30), traceStart.plusSeconds(30))

    private fun lookup(
        answer: ObservabilityResponse = ObservabilityResponse(200, """{"trace":{}}"""),
        lookupWindow: TimeWindow = traceWindow,
        id: String = traceId,
    ): Pair<Result<TraceLookup>, RecordingObservabilityHttp> {
        val http = RecordingObservabilityHttp(answer)
        val result = TempoTraceQueryService(http, Clock.fixed(traceStart.plusSeconds(3600), ZoneOffset.UTC)).trace(id, lookupWindow)
        return result to http
    }

    @Test
    fun `a trace lookup reads the v2 trace path with the window in whole seconds and waits the search timeout`() {
        val window = TimeWindow(Instant.parse("2026-12-19T17:04:05.750Z"), Instant.parse("2026-12-19T17:14:05.250Z"))

        val (_, http) = lookup(ObservabilityResponse(200, """{"trace":{}}"""), lookupWindow = window)

        val call = http.calls.single()
        assertThat(call.port).isEqualTo(3200)
        assertThat(call.path).startsWith("/api/v2/traces/$traceId?")
        assertThat(params(call))
            .containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    "start" to Instant.parse("2026-12-19T17:04:05Z").epochSecond.toString(),
                    "end" to Instant.parse("2026-12-19T17:14:06Z").epochSecond.toString(),
                ),
            )
        assertThat(call.timeout).isEqualTo(Duration.ofSeconds(130))
    }

    @Test
    fun `a trace in the window is decoded`() {
        val (result, _) = lookup(ObservabilityResponse(200, traceBody))

        val trace = (result.getOrThrow() as TraceLookup.Found).detail
        assertThat(trace.traceId).isEqualTo(traceId)
        assertThat(trace.spans).hasSize(3)
    }

    @Test
    fun `a trace that only touches the window's edge is found`() {
        // The root span runs 50 ms from traceStart; a window that ends at its start still holds it.
        val (result, _) = lookup(ObservabilityResponse(200, traceBody), lookupWindow = TimeWindow(traceStart.minusSeconds(60), traceStart))

        assertThat(result.getOrThrow()).isInstanceOf(TraceLookup.Found::class.java)
    }

    @Test
    fun `a trace Tempo returns with no span in the window is outside it, as Tempo's live store ignores the window`() {
        val before = TimeWindow(traceStart.plusSeconds(60), traceStart.plusSeconds(120))

        val (result, _) = lookup(ObservabilityResponse(200, traceBody), lookupWindow = before)

        assertThat(result.getOrThrow()).isEqualTo(TraceLookup.OutsideWindow)
    }

    @Test
    fun `an unknown trace, a 200 with an empty trace or a 404, is not found`() {
        val answers =
            listOf(
                ObservabilityResponse(200, """{"trace":{}}"""),
                ObservabilityResponse(200, """{"trace":{},"metrics":{}}"""),
                ObservabilityResponse(404, "trace not found"),
            )

        assertThat(answers.map { lookup(it).first.getOrThrow() }).containsOnly(TraceLookup.NotFound)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "../x", "a/b?c", "", "0000ABCDEF0123456789ABCDEF012345",
            "000abcdef0123456789abcdef012345", "00000abcdef0123456789abcdef012345",
        ],
    )
    fun `an ID that is not 32 lowercase hex digits fails naming it and asks Tempo nothing`(bad: String) {
        val (result, http) = lookup(ObservabilityResponse(200, traceBody), id = bad)

        assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("'$bad'")
        assertThat(http.calls).isEmpty()
    }

    @Test
    fun `a window that starts in the current second or later is null and asks Tempo nothing`() {
        val now = traceStart.plusSeconds(3600)

        val (result, http) = lookup(lookupWindow = TimeWindow(now, now.plusSeconds(60)))

        assertThat(result.getOrThrow()).isEqualTo(TraceLookup.NotFound)
        assertThat(http.calls).isEmpty()
    }

    @Test
    fun `an error status on a lookup fails naming Tempo, the status, the first line and the request path`() {
        val (result, http) = lookup(ObservabilityResponse(400, "trace IDs can only contain hex characters\nmore"))

        val error = result.exceptionOrNull() as TraceSearchException.BackendError
        assertThat(error.backend).isEqualTo("Tempo")
        assertThat(error.status).isEqualTo(400)
        assertThat(error.firstLine).isEqualTo("trace IDs can only contain hex characters")
        assertThat(error.query).isEqualTo(http.calls.single().path).startsWith("/api/v2/traces/$traceId?")
    }

    @Test
    fun `an error status with an empty body says so in its first line`() {
        val (result, _) = lookup(ObservabilityResponse(503, ""))

        val error = result.exceptionOrNull() as TraceSearchException.BackendError
        assertThat(error.firstLine).isEqualTo("(empty body)")
    }

    @Test
    fun `a lookup answered by a gateway timeout is timed out`() {
        val (result, _) = lookup(ObservabilityResponse(504, "context deadline exceeded"))

        assertThat(result.exceptionOrNull()).isInstanceOf(TraceSearchException.TimedOut::class.java)
    }

    @Test
    fun `a 200 lookup body that is not a trace fails naming its first line`() {
        val (html, _) = lookup(ObservabilityResponse(200, "<html>proxy error</html>\nmore"))
        val (badId, _) = lookup(ObservabilityResponse(200, traceBody.replace("oAAAAAAAAAE=", "not base64!")))

        assertThat(listOf(html, badId)).allSatisfy {
            assertThat(it.exceptionOrNull()).isInstanceOf(TraceSearchException.BadResponse::class.java)
        }
        assertThat((html.exceptionOrNull() as TraceSearchException.BadResponse).firstLine).isEqualTo("<html>proxy error</html>")
    }

    @Test
    fun `a lookup whose connection fails is an unreachable Tempo`() {
        val failure =
            TempoTraceQueryService(
                throwing(ConnectException("Connection refused")),
                Clock.fixed(traceStart.plusSeconds(3600), ZoneOffset.UTC),
            ).trace(traceId, traceWindow)
                .exceptionOrNull()

        assertThat(failure).isInstanceOf(TraceSearchException.Unreachable::class.java)
    }
}
