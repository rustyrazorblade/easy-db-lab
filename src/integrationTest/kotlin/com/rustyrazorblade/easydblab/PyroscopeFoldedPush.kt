package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.Constants
import org.assertj.core.api.Assertions.assertThat
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.time.Instant

/**
 * One folded-stack profile for Pyroscope's `/ingest`, typed so a test states what it stores: the
 * service, its labels, its stacks with their values, and the explicit window `[from, until]` the
 * profile covers. It exists so every profiling test pushes the same way, with the label syntax the
 * server needs.
 *
 * `/ingest` takes the series as `service{label=value,...}` and stores a quoted value with its
 * quotes, so [seriesName] writes every value bare (task 1.1 of the profiling-services change). A
 * folded push is stored as the CPU type, `process_cpu:cpu:nanoseconds:cpu:nanoseconds`.
 *
 * @property service the `service_name` the profile is stored under.
 * @property labels the other labels (`cluster`, `hostname`, `profiler`), written in the map's order.
 * @property stacks the folded stacks and their sample values.
 * @property from the start of the profile's window.
 * @property until the end of the profile's window.
 */
data class PyroscopeFoldedPush(
    val service: String,
    val labels: Map<String, String>,
    val stacks: List<FoldedStack>,
    val from: Instant,
    val until: Instant,
) {
    /** One stack, root frame first, with the value the profile holds for it. */
    data class FoldedStack(
        val frames: List<String>,
        val value: Long,
    ) {
        /** The stack as one folded line. */
        fun line(): String = "${frames.joinToString(";")} $value"
    }

    /** The series name `/ingest` takes: the service and its labels, values unquoted. */
    fun seriesName(): String = service + labels.entries.joinToString(",", "{", "}") { (key, value) -> "$key=$value" }

    /** The request body, one folded line per stack. */
    fun body(): String = stacks.joinToString("") { it.line() + "\n" }

    /**
     * POSTs the profile to the Pyroscope at [host]:[port] for [tenant] and asserts a 200 answer.
     */
    fun push(
        port: Int,
        tenant: String,
        host: String = "localhost",
    ) {
        val name = URLEncoder.encode(seriesName(), Charsets.UTF_8)
        val url = "http://$host:$port/ingest?name=$name&from=${from.epochSecond}&until=${until.epochSecond}&format=folded"
        val response =
            ObservabilityBackends.send(
                HttpRequest
                    .newBuilder(URI(url))
                    .header(Constants.Observability.TENANT_HEADER, tenant)
                    .POST(HttpRequest.BodyPublishers.ofString(body()))
                    .build(),
            )
        assertThat(response.statusCode()).describedAs("push of ${seriesName()}: ${response.body()}").isEqualTo(HTTP_OK)
    }

    private companion object {
        const val HTTP_OK = 200
    }
}
