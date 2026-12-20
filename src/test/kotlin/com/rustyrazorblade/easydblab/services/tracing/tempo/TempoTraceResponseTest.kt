package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.services.SpanRecord
import com.rustyrazorblade.easydblab.services.TraceDetail
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Decodes a Tempo 3.0.3 `/api/v2/traces/<id>` answer, saved from the pinned image by the trace-by-ID
 * probe (a 3-service trace whose ID starts with zeros), into the port's [TraceDetail].
 */
class TempoTraceResponseTest {
    private val fixtureBody =
        checkNotNull(javaClass.getResource("trace-response.json")) { "trace-response.json is missing" }.readText()

    private fun fixture(body: String = fixtureBody): TraceDetail = checkNotNull(TempoTraceResponse.parse(body).toDetail())

    private fun span(id: String): SpanRecord = fixture().spans.single { it.spanId == id }

    private val rootStart = Instant.EPOCH.plusNanos(1_797_747_099_787_895_775L)

    @Test
    fun `the trace and span IDs arrive in base64 and leave as lowercase hex, leading zeros kept`() {
        val trace = fixture()

        assertThat(trace.traceId).isEqualTo("0000abcdef0123456789abcdef012345")
        assertThat(trace.spans.map { it.spanId }).containsExactly("a000000000000001", "b000000000000001", "c000000000000002")
    }

    @Test
    fun `parent links are decoded, and a span with no parent is a root`() {
        assertThat(span("a000000000000001").parentSpanId).isNull()
        assertThat(span("b000000000000001").parentSpanId).isEqualTo("a000000000000001")
        assertThat(span("c000000000000002").parentSpanId).isEqualTo("b000000000000001")
    }

    @Test
    fun `the root span carries its resource's service, host and cluster, its times and its attributes as text`() {
        assertThat(span("a000000000000001")).isEqualTo(
            SpanRecord(
                spanId = "a000000000000001",
                parentSpanId = null,
                service = "svc-a",
                operation = "root",
                start = rootStart,
                end = rootStart.plusMillis(50),
                error = false,
                host = "app0",
                cluster = "lab-a",
                attributes = mapOf("n" to "42", "b" to "true", "d" to "1.5", "s" to "x"),
            ),
        )
    }

    @Test
    fun `each span takes the service and host of its own resource`() {
        assertThat(fixture().spans.map { Triple(it.operation, it.service, it.host) }).containsExactly(
            Triple("root", "svc-a", "app0"),
            Triple("child", "svc-b", "app1"),
            Triple("grandchild", "svc-c", "db0"),
        )
    }

    @Test
    fun `the error status is an error, by name or by number, and an empty status is not`() {
        assertThat(fixture().spans.filter { it.error }.map { it.spanId }).containsExactly("c000000000000002")

        val numeric = fixtureBody.replace("\"STATUS_CODE_ERROR\"", "2")
        assertThat(fixture(numeric).spans.filter { it.error }.map { it.spanId }).containsExactly("c000000000000002")
    }

    @Test
    fun `an empty parent ID is a root`() {
        val emptyParent = fixtureBody.replace("\"parentSpanId\":\"oAAAAAAAAAE=\"", "\"parentSpanId\":\"\"")

        assertThat(fixture(emptyParent).spans.single { it.spanId == "b000000000000001" }.parentSpanId).isNull()
    }

    @Test
    fun `a complete trace has no partial message, and a partial one carries Tempo's`() {
        assertThat(fixture().partialMessage).isNull()

        val partial = fixtureBody.trimEnd().removeSuffix("}") + ""","status":"PARTIAL","message":"trace too large to combine"}"""

        assertThat(fixture(partial).partialMessage).isEqualTo("trace too large to combine")
        assertThat(fixture(partial).spans).hasSize(3)
    }

    @Test
    fun `a partial trace with no message carries the default message`() {
        val partial = fixtureBody.trimEnd().removeSuffix("}") + ""","status":"PARTIAL"}"""

        assertThat(fixture(partial).partialMessage).isEqualTo("Tempo returned part of the trace")
    }

    @Test
    fun `a resource with no service name is unknown_service`() {
        val unnamed = fixtureBody.replace("""{"key":"service.name","value":{"stringValue":"svc-a"}},""", "")

        assertThat(fixture(unnamed).spans.map { it.service }).containsExactly("unknown_service", "svc-b", "svc-c")
    }

    @Test
    fun `an unknown trace, which Tempo answers with an empty trace, is null`() {
        assertThat(TempoTraceResponse.parse("""{"trace":{},"metrics":{}}""").toDetail()).isNull()
    }

    @Test
    fun `an ID that is not base64 is refused`() {
        val bad = fixtureBody.replace("oAAAAAAAAAE=", "not base64!")

        assertThatThrownBy { TempoTraceResponse.parse(bad).toDetail() }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
