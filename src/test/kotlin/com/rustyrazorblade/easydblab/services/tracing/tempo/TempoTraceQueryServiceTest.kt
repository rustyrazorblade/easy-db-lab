package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.ObservabilityHttp
import com.rustyrazorblade.easydblab.services.ObservabilityResponse
import com.rustyrazorblade.easydblab.services.RecordingObservabilityHttp
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant

/** The `/api/search` request [TempoTraceQueryService] sends, and how it reads Tempo's answers. */
class TempoTraceQueryServiceTest {
    private val window =
        TimeWindow(Instant.parse("2026-12-19T17:04:05.750Z"), Instant.parse("2026-12-19T17:14:05.250Z"))
    private val filter = TraceCriteria.Filter(cluster = "lab-1", service = "cassandra")

    private fun request(
        criteria: TraceCriteria = filter,
        order: TraceOrder = TraceOrder.RECENT,
        searchWindow: TimeWindow = window,
    ) = TraceSearchRequest(criteria, searchWindow, limit = 7, order = order)

    private fun params(call: RecordingObservabilityHttp.Call): Map<String, String> =
        call.path
            .substringAfter('?')
            .split('&')
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), StandardCharsets.UTF_8) }

    @Test
    fun `the search goes to Tempo's search path with the rendered query, limit and spans per spanset`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, """{"traces":[]}"""))

        TempoTraceQueryService(http).search(request()).getOrThrow()

        val call = http.calls.single()
        assertThat(call.method).isEqualTo("GET")
        assertThat(call.port).isEqualTo(Constants.K8s.TEMPO_PORT)
        assertThat(call.path).startsWith("/api/search?")
        assertThat(params(call))
            .containsEntry("q", TraceQl.render(filter, TraceOrder.RECENT))
            .containsEntry("limit", "7")
            .containsEntry("spss", "3")
    }

    @Test
    fun `start is rounded down and end up, in whole seconds`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        TempoTraceQueryService(http).search(request()).getOrThrow()

        assertThat(params(http.calls.single()))
            .containsEntry("start", Instant.parse("2026-12-19T17:04:05Z").epochSecond.toString())
            .containsEntry("end", Instant.parse("2026-12-19T17:14:06Z").epochSecond.toString())
    }

    @Test
    fun `a window inside one second still has two different ends, and a whole-second end is kept`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"), ObservabilityResponse(200, "{}"))
        val service = TempoTraceQueryService(http)
        val second = Instant.parse("2026-12-19T17:00:00Z")

        service.search(request(searchWindow = TimeWindow(second.plusMillis(100), second.plusMillis(200)))).getOrThrow()
        service.search(request(searchWindow = TimeWindow(second.minusSeconds(60), second))).getOrThrow()

        val (short, whole) = http.calls.map(::params)
        assertThat(short["start"]).isEqualTo(second.epochSecond.toString())
        assertThat(short["end"]).isEqualTo((second.epochSecond + 1).toString())
        assertThat(whole["end"]).isEqualTo(second.epochSecond.toString())
    }

    @Test
    fun `the search waits the tracing search timeout`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        TempoTraceQueryService(http).search(request()).getOrThrow()

        assertThat(http.calls.single().timeout).isEqualTo(Constants.Tracing.SEARCH_TIMEOUT)
    }

    @Test
    fun `a native query is sent exactly as typed, with no cluster scope and no hint`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))
        val query = """{ resource.service.name = "qa-synthetic" }"""

        TempoTraceQueryService(http).search(request(TraceCriteria.Native(query))).getOrThrow()

        assertThat(params(http.calls.single())).containsEntry("q", query)
    }

    @Test
    fun `the answer is decoded into summaries`() {
        val body =
            """{"traces":[{"traceID":"abc","rootServiceName":"svc","rootTraceName":"op","startTimeUnixNano":"1000",""" +
                """"durationMs":3}],"metrics":{"inspectedBytes":"99"}}"""
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, body))

        val result = TempoTraceQueryService(http).search(request()).getOrThrow()

        assertThat(result.inspectedBytes).isEqualTo(99L)
        assertThat(result.traces.single().traceId).isEqualTo("abc".padStart(32, '0'))
        assertThat(result.traces.single().duration).isEqualTo(Duration.ofMillis(3))
    }

    @Test
    fun `an error status fails naming Tempo, the status and the first line of the body`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(400, "range specified by start and end exceeds 168h0m0s\nmore"))

        val failure = TempoTraceQueryService(http).search(request()).exceptionOrNull()

        assertThat(failure).isInstanceOf(TraceSearchException.BackendError::class.java)
        val error = failure as TraceSearchException.BackendError
        assertThat(error.backend).isEqualTo("Tempo")
        assertThat(error.status).isEqualTo(400)
        assertThat(error.firstLine).isEqualTo("range specified by start and end exceeds 168h0m0s")
    }

    @Test
    fun `a gateway timeout from Tempo is a timed-out search`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(504, "context deadline exceeded"))

        assertThat(TempoTraceQueryService(http).search(request()).exceptionOrNull())
            .isInstanceOf(TraceSearchException.TimedOut::class.java)
    }

    @Test
    fun `a search our side stops waiting for is a timed-out search`() {
        val http =
            object : ObservabilityHttp {
                override fun get(
                    port: Int,
                    pathAndQuery: String,
                    timeout: Duration,
                ): ObservabilityResponse = throw SocketTimeoutException("timeout")

                override fun post(
                    port: Int,
                    path: String,
                    body: String,
                    contentType: String,
                    timeout: Duration,
                ): ObservabilityResponse = error("the search never posts")
            }

        val failure = TempoTraceQueryService(http).search(request()).exceptionOrNull()

        assertThat(failure).isInstanceOf(TraceSearchException.TimedOut::class.java).hasCauseInstanceOf(SocketTimeoutException::class.java)
    }
}
