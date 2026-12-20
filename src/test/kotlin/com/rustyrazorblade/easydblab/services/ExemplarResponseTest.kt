package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

/**
 * Decodes `query_exemplars` bodies through the production parser ([DefaultMimirQueryService.exemplars]):
 * a real body saved by `ExemplarsReachMimirIntegrationTest`, and the `trace_id` forms one by one.
 */
class ExemplarResponseTest {
    private val window = TimeWindow(Instant.ofEpochSecond(100), Instant.ofEpochSecond(200))

    private fun decode(body: String): List<ExemplarSeries> =
        DefaultMimirQueryService(RecordingObservabilityHttp(ObservabilityResponse(200, body)))
            .exemplars(PromSelector("m"), window)
            .getOrThrow()

    @Test
    fun `a real Mimir body keeps every exemplar with its series, value and time, and a 32-digit trace ID`() {
        val body = checkNotNull(javaClass.getResource(FIXTURE)) { "missing $FIXTURE" }.readText()
        val raw =
            Json
                .parseToJsonElement(body)
                .jsonObject
                .getValue("data")
                .jsonArray
                .map { it.jsonObject }

        val series = decode(body)

        assertThat(series.map { it.labels.keys }).isNotEmpty.allMatch { "le" in it && "service_name" in it }
        assertThat(series.flatMap { it.exemplars }.map { it.traceId }).isNotEmpty.allMatch { HEX_32.matches(it) }
        val expected =
            raw.flatMap { s ->
                s.getValue("exemplars").jsonArray.map { e ->
                    val exemplar = e.jsonObject
                    Triple(
                        exemplar
                            .getValue("labels")
                            .jsonObject
                            .getValue("trace_id")
                            .jsonPrimitive.content,
                        exemplar
                            .getValue("value")
                            .jsonPrimitive.content
                            .toDouble(),
                        Instant.ofEpochMilli(BigDecimal(exemplar.getValue("timestamp").jsonPrimitive.content).movePointRight(3).toLong()),
                    )
                }
            }
        assertThat(series.flatMap { it.exemplars }.map { Triple(it.traceId, it.value, it.time) }).containsExactlyElementsOf(expected)
    }

    /** Each `trace_id` form and what it reads as; null means the exemplar is dropped. */
    @Test
    fun `a trace_id label is read as 32 lowercase hex digits and an exemplar without a usable one is dropped`() {
        val cases =
            listOf(
                """"trace_id":"0123456789abcdef0123456789abcdef"""" to "0123456789abcdef0123456789abcdef",
                """"trace_id":"ABCDEF0123456789ABCDEF0123456789"""" to "abcdef0123456789abcdef0123456789",
                """"trace_id":"1f"""" to "0000000000000000000000000000001f",
                """"trace_id":"xyz"""" to null,
                "\"trace_id\":\"\"" to null,
                """"trace_id":"0123456789abcdef0123456789abcdef0"""" to null,
                """"span_id":"0123456789abcdef"""" to null,
            )

        cases.forEach { (label, expected) ->
            val body =
                """{"status":"success","data":[{"seriesLabels":{"le":"2"},"exemplars":[
                   {"labels":{$label},"value":"1.5","timestamp":150.25},
                   {"labels":{"trace_id":"ff"},"value":"2","timestamp":151}]}]}"""

            val ids = decode(body).single().exemplars.map { it.traceId }

            assertThat(ids).describedAs(label).containsExactlyElementsOf(listOfNotNull(expected, "ff".padStart(32, '0')))
        }
    }

    @Test
    fun `a series left with no usable exemplar is not returned`() {
        val body = """{"status":"success","data":[{"seriesLabels":{"le":"2"},"exemplars":[{"labels":{},"value":"1","timestamp":150}]}]}"""

        assertThat(decode(body)).isEmpty()
    }

    private companion object {
        const val FIXTURE = "/com/rustyrazorblade/easydblab/services/mimir/exemplars-response.json"
        val HEX_32 = Regex("[0-9a-f]{32}")
    }
}
