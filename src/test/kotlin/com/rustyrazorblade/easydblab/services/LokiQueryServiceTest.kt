package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant

/** The range query [DefaultLokiQueryService] sends to Loki, how it reads the answer, and what each failure says. */
class LokiQueryServiceTest {
    private val twoStreams =
        """
        {"status":"success","data":{"resultType":"streams","result":[
          {"stream":{"cluster":"lab-1","source":"cassandra","host_name":"db0"},
           "values":[["1790000000000000000","older line"],["1790000002000000000","newest line"]]},
          {"stream":{"cluster":"lab-1","source":"journald","host_name":"db1","systemd_unit":"docker.service"},
           "values":[["1790000001000000000","middle line"]]}]}}
        """.trimIndent()

    private val window = TimeWindow(Instant.ofEpochSecond(1_789_999_000), Instant.ofEpochSecond(1_790_000_500, 123_456_789))

    private fun params(path: String): Map<String, String> =
        path
            .substringAfter("?")
            .split("&")
            .associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }

    @Test
    fun `a query goes to Loki's range API, newest first, with the window in nanoseconds and the limit`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, twoStreams))

        DefaultLokiQueryService(http).query("""{cluster="lab-1"}""", window, limit = 50).getOrThrow()

        val call = http.calls.single()
        assertThat(call.port).isEqualTo(3100)
        assertThat(call.path).startsWith("/loki/api/v1/query_range?")
        assertThat(params(call.path)).doesNotContainKey("since")
        assertThat(params(call.path)).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "query" to """{cluster="lab-1"}""",
                "start" to "1789999000000000000",
                "end" to "1790000500123456789",
                "limit" to "50",
                "direction" to "backward",
            ),
        )
    }

    @Test
    fun `lines from every stream come back newest first, with their source, host and unit`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, twoStreams))

        val lines = DefaultLokiQueryService(http).query("""{cluster="lab-1"}""", window, 100).getOrThrow()

        assertThat(lines).containsExactly(
            "[2026-09-21T14:13:22Z] [cassandra] [db0] newest line",
            "[2026-09-21T14:13:21Z] [journald] [db1] [docker.service] middle line",
            "[2026-09-21T14:13:20Z] [cassandra] [db0] older line",
        )
    }

    @Test
    fun `a refused query fails with Loki's answer`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(400, "parse error at line 1"))

        val result = DefaultLokiQueryService(http).query("{", window, 10)

        assertThat(result.exceptionOrNull()).hasMessageContaining("400").hasMessageContaining("parse error")
    }

    @Test
    fun `a refused query names the window and only the first line of the body`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(500, "too many outstanding requests\ngoroutine dump"))

        val result = DefaultLokiQueryService(http).query("{", window, 10)

        assertThat(result.exceptionOrNull())
            .hasMessage("Loki query of ${window.start} to ${window.end} failed with status 500: too many outstanding requests")
    }

    @Test
    fun `a query our side stops waiting for names Loki, the window and the wait`() {
        val result = DefaultLokiQueryService(throwing(SocketTimeoutException("timeout"))).query("{", window, 10)

        assertThat(result.exceptionOrNull())
            .hasMessage("Loki query of ${window.start} to ${window.end} timed out after 30s")
            .hasCauseInstanceOf(SocketTimeoutException::class.java)
    }

    @Test
    fun `a connection that fails names Loki`() {
        val result = DefaultLokiQueryService(throwing(ConnectException("Connection refused"))).query("{", window, 10)

        assertThat(result.exceptionOrNull()).hasMessage("Could not reach Loki: Connection refused")
    }

    @Test
    fun `an interrupted query is passed through as it is`() {
        val result = DefaultLokiQueryService(throwing(InterruptedIOException("interrupted"))).query("{", window, 10)

        assertThat(result.exceptionOrNull()).isExactlyInstanceOf(InterruptedIOException::class.java)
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
            ): ObservabilityResponse = error("the query never posts")
        }
}
