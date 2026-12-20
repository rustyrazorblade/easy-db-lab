package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.URLDecoder
import java.time.Duration
import java.time.Instant

class MimirQueryServiceTest {
    @Test
    fun `an instant query goes to Mimir's Prometheus API and returns each series with its value`() {
        val http =
            RecordingObservabilityHttp(
                ObservabilityResponse(
                    200,
                    """
                    {"status":"success","data":{"resultType":"vector","result":[
                      {"metric":{"host_name":"db-0"},"value":[1709913600,"34.2"]},
                      {"metric":{"host_name":"db-1"},"value":[1709913600,"NaN"]}]}}
                    """.trimIndent(),
                ),
            )

        val results = DefaultMimirQueryService(http).query("""up{cluster="lab-1"}""").getOrThrow()

        val call = http.calls.single()
        assertThat(call.port).isEqualTo(9009)
        assertThat(call.path).startsWith("/prometheus/api/v1/query?query=")
        assertThat(URLDecoder.decode(call.path.substringAfter("query="), Charsets.UTF_8)).isEqualTo("""up{cluster="lab-1"}""")
        assertThat(results.map { it.metric["host_name"] to it.numericValue() }).containsExactly("db-0" to 34.2, "db-1" to null)
    }

    @Test
    fun `a refusal with an empty body says so in its first line`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(503, ""))

        val failure = DefaultMimirQueryService(http).query("up").exceptionOrNull() as MimirQueryException.Refused

        assertThat(failure.firstLine).isEqualTo("(empty body)")
    }

    @Test
    fun `a refused query fails with Mimir's answer`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(400, "bad_data: parse error"))

        val result = DefaultMimirQueryService(http).query("up{")

        assertThat(result.exceptionOrNull()).hasMessageContaining("400").hasMessageContaining("parse error")
    }

    @Test
    fun `an error status in a 200 body fails`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, """{"status":"error","errorType":"timeout","error":"slow"}"""))

        assertThat(DefaultMimirQueryService(http).query("up").exceptionOrNull()).hasMessageContaining("timeout")
    }

    @Test
    fun `the evaluation time is sent only when given`() {
        val http = RecordingObservabilityHttp()
        val service = DefaultMimirQueryService(http)

        service.query("up")
        service.query("up", at = Instant.ofEpochMilli(1_734_600_000_123))

        assertThat(http.calls[0].path).doesNotContain("time=")
        assertThat(http.calls[1].path).endsWith("&time=1734600000.123")
    }

    @Test
    fun `the timeout is passed to the request`() {
        val http = RecordingObservabilityHttp()
        val service = DefaultMimirQueryService(http)

        service.query("up")
        service.query("up", timeout = Duration.ofSeconds(130))

        assertThat(http.calls.map { it.timeout }).containsExactly(ObservabilityHttp.DEFAULT_TIMEOUT, Duration.ofSeconds(130))
    }

    @Test
    fun `an exemplar query sends the encoded selector and the window's ends and reads each series`() {
        val http =
            RecordingObservabilityHttp(
                ObservabilityResponse(
                    200,
                    """
                    {"status":"success","data":[
                      {"seriesLabels":{"le":"+Inf","service_name":"svc"},
                       "exemplars":[{"labels":{"trace_id":"ABC"},"value":"12000","timestamp":1734600000.123}]}]}
                    """.trimIndent(),
                ),
            )
        val selector = PromSelector("m_bucket").with(PromMatcher.re("le", PromQl.regexAlternation(listOf("+Inf", "1.4"))))
        val window = TimeWindow(Instant.ofEpochMilli(1_734_599_000_000), Instant.ofEpochMilli(1_734_600_000_456))

        val series = DefaultMimirQueryService(http).exemplars(selector, window, Duration.ofSeconds(7)).getOrThrow()

        val call = http.calls.single()
        assertThat(call.port).isEqualTo(9009)
        assertThat(call.timeout).isEqualTo(Duration.ofSeconds(7))
        assertThat(call.path).startsWith("/prometheus/api/v1/query_exemplars?query=")
        assertThat(call.path).endsWith("&start=1734599000.000&end=1734600000.456")
        assertThat(call.path).doesNotContain("+", "|", "\\", "{", "\"")
        assertThat(URLDecoder.decode(call.path.substringAfter("query=").substringBefore("&start="), Charsets.UTF_8))
            .isEqualTo(selector.render())
        assertThat(series).containsExactly(
            ExemplarSeries(
                mapOf("le" to "+Inf", "service_name" to "svc"),
                listOf(Exemplar("00000000000000000000000000000abc", 12000.0, Instant.ofEpochMilli(1_734_600_000_123))),
            ),
        )
    }

    /** Each way Mimir can fail to answer an exemplar query, and the failure it gives. */
    @Test
    fun `an exemplar query fails as an instant query does`() {
        val window = TimeWindow(Instant.ofEpochSecond(100), Instant.ofEpochSecond(200))
        val cases =
            listOf(
                ObservabilityResponse(400, """{"status":"error","errorType":"bad_data","error":"parse error"}""") to
                    Triple(MimirQueryException.Refused::class.java, 400, "bad_data"),
                ObservabilityResponse(503, "") to Triple(MimirQueryException.Refused::class.java, 503, null),
                ObservabilityResponse(200, """{"status":"error","errorType":"timeout","error":"slow"}""") to
                    Triple(MimirQueryException.Refused::class.java, 200, "timeout"),
                ObservabilityResponse(200, "<html>proxy</html>") to Triple(MimirQueryException.Unreadable::class.java, 200, null),
                ObservabilityResponse(
                    200,
                    """{"status":"success","data":[{"seriesLabels":{},"exemplars":[{"labels":{"trace_id":"a"},"value":"1","timestamp":"soon"}]}]}""",
                ) to Triple(MimirQueryException.Unreadable::class.java, 200, null),
            )

        cases.forEach { (answer, expected) ->
            val (type, status, errorType) = expected
            val failure =
                DefaultMimirQueryService(
                    RecordingObservabilityHttp(answer),
                ).exemplars(PromSelector("m"), window).exceptionOrNull()

            assertThat(failure).describedAs(answer.body).isInstanceOf(type)
            assertThat((failure as MimirQueryException).status).describedAs(answer.body).isEqualTo(status)
            assertThat((failure as? MimirQueryException.Refused)?.errorType).describedAs(answer.body).isEqualTo(errorType)
        }
    }
}
