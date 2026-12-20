package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.TraceSummary
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/**
 * Decodes a Tempo 3.0.3 `/api/search` answer, in the shape the pinned image returned with
 * `| select(resource.host.name)`, into the port's [TraceSummary] rows.
 */
class TempoSearchResponseTest {
    private fun fixture(): TraceSearchResult {
        val body =
            checkNotNull(javaClass.getResource("search-response.json")) { "search-response.json is missing" }.readText()
        return TempoSearchResponse.parse(body).toResult()
    }

    private fun trace(idSuffix: String): TraceSummary = fixture().traces.single { it.traceId.endsWith(idSuffix) }

    @Test
    fun `a trace maps to its summary`() {
        assertThat(fixture().traces.first()).isEqualTo(
            TraceSummary(
                traceId = "11111111111111111111111111111111",
                start = Instant.ofEpochSecond(1_797_706_770L, 554_779_250L),
                rootService = "probe-shape",
                rootOperation = "op",
                duration = Duration.ofMillis(12),
                spanCount = 1,
                errorSpanCount = 0,
                hosts = listOf("app0"),
                moreHosts = false,
            ),
        )
    }

    @Test
    fun `an id Tempo trimmed of its leading zeros is padded back to 32 digits`() {
        assertThat(fixture().traces.map { it.traceId }).contains("0000000000abcdef0123456789abcdef")
        assertThat(fixture().traces).allSatisfy { assertThat(it.traceId).matches("[0-9a-f]{32}") }
    }

    @Test
    fun `a trace with no durationMs, under a millisecond, has a zero duration`() {
        assertThat(trace("2222").duration).isEqualTo(Duration.ZERO)
    }

    @Test
    fun `span and error counts are summed over every service of the trace`() {
        val stress = trace("abcdef")

        assertThat(stress.spanCount).isEqualTo(7)
        assertThat(stress.errorSpanCount).isEqualTo(3)
    }

    @Test
    fun `the not-yet-received root maps to no root service and operation`() {
        val rootless = trace("3333")

        assertThat(rootless.rootService).isNull()
        assertThat(rootless.rootOperation).isNull()
    }

    @Test
    fun `hosts are distinct and in order, and more matched spans than returned sets moreHosts`() {
        val fanOut = trace("4444")

        assertThat(fanOut.hosts).containsExactly("app0", "app1")
        assertThat(fanOut.moreHosts).isTrue()
        assertThat(trace("1111").moreHosts).isFalse()
    }

    @Test
    fun `the inspected bytes, sent as a string, are read as a number`() {
        assertThat(fixture().inspectedBytes).isEqualTo(40_644L)
    }

    @Test
    fun `a trace with no stats or spans has no counts or hosts, and an empty answer has no traces`() {
        val result = TempoSearchResponse.parse("""{"traces":[{"traceID":"ab","startTimeUnixNano":"5"}]}""").toResult()

        assertThat(result.inspectedBytes).isNull()
        assertThat(result.traces.single().spanCount).isNull()
        assertThat(result.traces.single().errorSpanCount).isNull()
        assertThat(result.traces.single().hosts).isEmpty()
        assertThat(TempoSearchResponse.parse("{}").toResult().traces).isEmpty()
    }

    @Test
    fun `an older answer with only spanSet still names its hosts`() {
        val body =
            """{"traces":[{"traceID":"ab","startTimeUnixNano":"5","spanSet":{"matched":2,"spans":[""" +
                span("s1", "db0") + "]}}]}"

        val trace =
            TempoSearchResponse
                .parse(body)
                .toResult()
                .traces
                .single()

        assertThat(trace.hosts).containsExactly("db0")
        assertThat(trace.moreHosts).isTrue()
    }

    @Test
    fun `hosts are merged over every spanset, and spanSets wins over spanSet`() {
        // An --errors search: one spanset of the filter and one of the error span, each on its own host.
        val body =
            """{"traces":[{"traceID":"ab","startTimeUnixNano":"5",""" +
                """"spanSet":{"matched":1,"spans":[""" + span("s0", "ignored") + "]}," +
                """"spanSets":[{"matched":1,"spans":[""" + span("s1", "app0") + "]}," +
                """{"matched":3,"spans":[""" + span("s2", "db1") + "," + span("s3", "app0") + "]}]}]}"

        val trace =
            TempoSearchResponse
                .parse(body)
                .toResult()
                .traces
                .single()

        assertThat(trace.hosts).containsExactly("app0", "db1")
        assertThat(trace.moreHosts).isTrue()
    }

    private fun span(
        id: String,
        host: String,
    ): String = """{"spanID":"$id","attributes":[{"key":"host.name","value":{"stringValue":"$host"}}]}"""
}
