package com.rustyrazorblade.easydblab.services.tracing.mimir

import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.DefaultMimirQueryService
import com.rustyrazorblade.easydblab.services.ExemplarSeries
import com.rustyrazorblade.easydblab.services.ObservabilityResponse
import com.rustyrazorblade.easydblab.services.PromSelector
import com.rustyrazorblade.easydblab.services.RecordingObservabilityHttp
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplar
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The choice of each group's exemplar in [AggregateAssembly], on a real Mimir `query_exemplars`
 * body read through the production parser: the slow span of `slow-op` on the `+Inf` series, and
 * two 1 ms spans of `fast-op` on the `le="2"` series, all of one service.
 */
class AggregateExemplarTest {
    private val window = TimeWindow(Instant.ofEpochSecond(100), Instant.ofEpochSecond(200))
    private val time = Instant.ofEpochMilli(1797792644706)

    private fun fixture(): List<ExemplarSeries> {
        val body = checkNotNull(javaClass.getResource(FIXTURE)) { "missing $FIXTURE" }.readText()
        return DefaultMimirQueryService(RecordingObservabilityHttp(ObservabilityResponse(200, body)))
            .exemplars(PromSelector("m"), window)
            .getOrThrow()
    }

    private val slow = SpanExemplar("f950f477f19446d080c3fd3cd7e76576", 12000.0, time)

    @Test
    fun `each series goes to the group its label names`() {
        val groups = AggregateAssembly.slowestByGroup(fixture(), "span_name")

        assertThat(groups.keys).containsExactlyInAnyOrder("slow-op", "fast-op")
        assertThat(groups.getValue("slow-op")).isEqualTo(slow)
        assertThat(groups.getValue("fast-op").durationMs).isEqualTo(1.0)
        assertThat(groups.getValue("fast-op").traceId).isIn("0ae05dca7c244398bb8a95aa9b749a3b", "b02b36d9d5904210bb9a63e95e44211f")
    }

    @Test
    fun `a group takes its slowest exemplar whatever the order of the series`() {
        val series = fixture()

        assertThat(AggregateAssembly.slowestByGroup(series, "service_name").getValue("exemplar-svc")).isEqualTo(slow)
        assertThat(AggregateAssembly.slowestByGroup(series.reversed(), "service_name").getValue("exemplar-svc")).isEqualTo(slow)
    }

    @Test
    fun `a group whose top bucket has no exemplar takes the next bucket's, with the exemplar's time`() {
        val withoutTop = fixture().filter { it.labels["le"] != "+Inf" }

        val group = AggregateAssembly.slowestByGroup(withoutTop, "service_name").getValue("exemplar-svc")

        assertThat(group.durationMs).isEqualTo(1.0)
        assertThat(group.time).isEqualTo(time)
    }

    @Test
    fun `a series without the label goes to the none group`() {
        val groups = AggregateAssembly.slowestByGroup(fixture(), "http_route")

        assertThat(groups.keys).containsExactly("(none)")
        assertThat(groups.getValue("(none)")).isEqualTo(slow)
    }

    private companion object {
        const val FIXTURE = "/com/rustyrazorblade/easydblab/services/mimir/exemplars-response.json"
    }
}
