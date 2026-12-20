package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.Constants
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import java.net.URI
import java.net.http.HttpRequest

/**
 * One OTLP/HTTP JSON trace request, built from typed resources and spans, so a test states the
 * traces it wants (clusters, hosts, services, errors, attributes) instead of hand-writing JSON.
 * [toJson] gives the body; [push] POSTs it to a collector or Tempo OTLP/HTTP port.
 */
class OtlpSpans(
    private val resources: List<OtlpResource>,
) {
    /** The request body: one `resourceSpans` entry per resource, in order. */
    fun toJson(): String = JSON.encodeToString(WireRequest(resources.map { it.toWire() }))

    /**
     * POSTs the body to `http://[host]:[port]/v1/traces` for [tenant] and asserts a 2xx answer
     * (or exactly [expectStatus] when given).
     */
    fun push(
        port: Int,
        tenant: String,
        host: String = "localhost",
        expectStatus: Int? = null,
    ) {
        val response =
            ObservabilityBackends.send(
                HttpRequest
                    .newBuilder(URI("http://$host:$port/v1/traces"))
                    .header("Content-Type", "application/json")
                    .header(Constants.Observability.TENANT_HEADER, tenant)
                    .POST(HttpRequest.BodyPublishers.ofString(toJson()))
                    .build(),
            )
        val status = response.statusCode()
        if (expectStatus != null) {
            assertThat(status).describedAs(response.body()).isEqualTo(expectStatus)
        } else {
            assertThat(status).describedAs(response.body()).isBetween(HTTP_OK, HTTP_LAST_SUCCESS)
        }
    }

    companion object {
        private const val HTTP_OK = 200
        private const val HTTP_LAST_SUCCESS = 299

        @OptIn(ExperimentalSerializationApi::class)
        private val JSON = Json { explicitNulls = false }

        /** A request holding the given [resources]. */
        fun of(vararg resources: OtlpResource): OtlpSpans = OtlpSpans(resources.toList())

        /** A request holding one resource for [service] with [spans]. */
        fun of(
            service: String,
            vararg spans: OtlpSpan,
        ): OtlpSpans = of(OtlpResource(service, spans = spans.toList()))
    }
}

/**
 * A resource: the emitting [service] (`service.name`), an optional [host] (`host.name`), other
 * resource [attributes] (for example `cluster`), and the [spans] it emitted.
 * Attribute values may be [String], [Int], [Long], [Double] or [Boolean].
 */
data class OtlpResource(
    val service: String,
    val host: String? = null,
    val attributes: Map<String, Any> = emptyMap(),
    val spans: List<OtlpSpan> = emptyList(),
) {
    internal fun toWire(): WireResourceSpans {
        val all =
            buildList {
                add(WireKeyValue.of("service.name", service))
                host?.let { add(WireKeyValue.of("host.name", it)) }
                attributes.forEach { (key, value) -> add(WireKeyValue.of(key, value)) }
            }
        return WireResourceSpans(WireResource(all), listOf(WireScopeSpans(spans.map { it.toWire() })))
    }
}

/**
 * A span. [traceId] is 32 hex digits and [spanId] 16 (a trace ID may start with `0`);
 * [parentSpanId] is 16 hex digits when the span has a parent. [startNanos] is epoch nanoseconds.
 * [error] sets the OTLP error status. Attribute values may be [String], [Int], [Long], [Double]
 * or [Boolean].
 */
data class OtlpSpan(
    val traceId: String,
    val spanId: String,
    val name: String,
    val startNanos: Long = System.currentTimeMillis() * NANOS_PER_MILLI,
    val durationNanos: Long = NANOS_PER_MILLI,
    val parentSpanId: String? = null,
    val error: Boolean = false,
    val attributes: Map<String, Any> = emptyMap(),
) {
    init {
        require(HEX_32.matches(traceId)) { "trace id must be 32 hex digits: $traceId" }
        require(HEX_16.matches(spanId)) { "span id must be 16 hex digits: $spanId" }
        require(parentSpanId == null || HEX_16.matches(parentSpanId)) { "parent span id must be 16 hex digits: $parentSpanId" }
    }

    internal fun toWire(): WireSpan =
        WireSpan(
            traceId = traceId,
            spanId = spanId,
            parentSpanId = parentSpanId,
            name = name,
            kind = SPAN_KIND_INTERNAL,
            startTimeUnixNano = startNanos.toString(),
            endTimeUnixNano = (startNanos + durationNanos).toString(),
            attributes = attributes.map { (key, value) -> WireKeyValue.of(key, value) }.takeIf { it.isNotEmpty() },
            status = if (error) WireStatus(STATUS_ERROR) else null,
        )

    companion object {
        /** Nanoseconds in a millisecond. */
        const val NANOS_PER_MILLI = 1_000_000L
        private const val SPAN_KIND_INTERNAL = 1
        private const val STATUS_ERROR = 2
        private val HEX_32 = Regex("[0-9a-f]{32}")
        private val HEX_16 = Regex("[0-9a-f]{16}")
    }
}

@Serializable
internal data class WireRequest(
    val resourceSpans: List<WireResourceSpans>,
)

@Serializable
internal data class WireResourceSpans(
    val resource: WireResource,
    val scopeSpans: List<WireScopeSpans>,
)

@Serializable
internal data class WireResource(
    val attributes: List<WireKeyValue>,
)

@Serializable
internal data class WireScopeSpans(
    val spans: List<WireSpan>,
)

@Serializable
internal data class WireSpan(
    val traceId: String,
    val spanId: String,
    val parentSpanId: String? = null,
    val name: String,
    val kind: Int,
    val startTimeUnixNano: String,
    val endTimeUnixNano: String,
    val attributes: List<WireKeyValue>? = null,
    val status: WireStatus? = null,
)

@Serializable
internal data class WireStatus(
    val code: Int,
)

@Serializable
internal data class WireKeyValue(
    val key: String,
    val value: WireValue,
) {
    companion object {
        /** A key with its value typed by the Kotlin type of [value]; OTLP JSON carries an int as a string. */
        fun of(
            key: String,
            value: Any,
        ): WireKeyValue =
            WireKeyValue(
                key,
                when (value) {
                    is String -> WireValue(stringValue = value)
                    is Int -> WireValue(intValue = value.toString())
                    is Long -> WireValue(intValue = value.toString())
                    is Double -> WireValue(doubleValue = value)
                    is Boolean -> WireValue(boolValue = value)
                    else -> throw IllegalArgumentException("unsupported OTLP attribute type for $key: ${value::class}")
                },
            )
    }
}

@Serializable
internal data class WireValue(
    val stringValue: String? = null,
    val intValue: String? = null,
    val doubleValue: Double? = null,
    val boolValue: Boolean? = null,
)
