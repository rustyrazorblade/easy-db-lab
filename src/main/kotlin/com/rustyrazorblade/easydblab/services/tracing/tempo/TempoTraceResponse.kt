package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.services.SpanRecord
import com.rustyrazorblade.easydblab.services.TraceDetail
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.Base64
import java.util.HexFormat

/**
 * The body of Tempo's `/api/v2/traces/<id>` answer, as Tempo 3.0.3 sends it, and its mapping to the
 * port's [TraceDetail].
 *
 * The trace is OTLP JSON under `trace`, with every ID in base64 of its raw bytes; the mapping turns
 * them into lowercase hex. A root span has no `parentSpanId`. A span's status code arrives as the
 * enum name (`STATUS_CODE_ERROR`); the number 2 is read the same way. An unknown trace is a 200
 * with an empty `trace`, which maps to null. `status: PARTIAL` with its `message` sits beside
 * `trace` when Tempo could not combine the whole trace. Unknown fields are ignored.
 */
@Serializable
data class TempoTraceResponse(
    val trace: TempoOtlpTrace = TempoOtlpTrace(),
    val status: String? = null,
    val message: String? = null,
) {
    /**
     * This trace as the port's detail, or null when Tempo holds no span of it.
     *
     * @throws IllegalArgumentException when an ID is not base64 or a time is not a number.
     */
    fun toDetail(): TraceDetail? {
        val spans = trace.resourceSpans.flatMap { it.toRecords() }
        val traceId = trace.resourceSpans.firstNotNullOfOrNull { it.firstTraceId() } ?: return null
        return TraceDetail(
            traceId = hex(traceId),
            spans = spans,
            partialMessage = if (status == PARTIAL) message ?: PARTIAL_WITHOUT_MESSAGE else null,
        )
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }
        private const val PARTIAL = "PARTIAL"
        private const val PARTIAL_WITHOUT_MESSAGE = "Tempo returned part of the trace"

        /** Decodes [body], an `/api/v2/traces/<id>` answer. */
        fun parse(body: String): TempoTraceResponse = JSON.decodeFromString(serializer(), body)

        /** [base64], an OTLP JSON ID, as lowercase hex. */
        internal fun hex(base64: String): String = HexFormat.of().formatHex(Base64.getDecoder().decode(base64))
    }
}

/** The OTLP trace of a [TempoTraceResponse]; empty when Tempo holds no such trace. */
@Serializable
data class TempoOtlpTrace(
    val resourceSpans: List<TempoResourceSpans> = emptyList(),
)

/** One resource (a service on a host) and its spans. */
@Serializable
data class TempoResourceSpans(
    val resource: TempoResource = TempoResource(),
    val scopeSpans: List<TempoScopeSpans> = emptyList(),
) {
    /** Every span of this resource as the port's record, with the resource's service, host and cluster. */
    fun toRecords(): List<SpanRecord> {
        val attributes = resource.attributes.associate { it.key to it.text() }
        val service = attributes[SERVICE_NAME] ?: UNKNOWN_SERVICE
        return scopeSpans.flatMap { it.spans }.map { span ->
            span.toRecord(service = service, host = attributes[HOST_NAME], cluster = attributes[CLUSTER])
        }
    }

    /** The trace ID of this resource's first span, in base64, or null when it has none. */
    fun firstTraceId(): String? = scopeSpans.firstNotNullOfOrNull { scope -> scope.spans.firstOrNull()?.traceId }

    private companion object {
        const val SERVICE_NAME = "service.name"
        const val HOST_NAME = "host.name"
        const val CLUSTER = "cluster"

        /** What OpenTelemetry names a service that set no `service.name`. */
        const val UNKNOWN_SERVICE = "unknown_service"
    }
}

/** A resource's attributes. */
@Serializable
data class TempoResource(
    val attributes: List<TempoKeyValue> = emptyList(),
)

/** One instrumentation scope's spans; the scope itself is not read. */
@Serializable
data class TempoScopeSpans(
    val spans: List<TempoOtlpSpan> = emptyList(),
)

/** One OTLP span, IDs in base64 and times in epoch nanoseconds as strings. */
@Serializable
data class TempoOtlpSpan(
    val traceId: String,
    val spanId: String,
    val parentSpanId: String? = null,
    val name: String = "",
    val startTimeUnixNano: String,
    val endTimeUnixNano: String,
    val attributes: List<TempoKeyValue> = emptyList(),
    val status: TempoOtlpStatus = TempoOtlpStatus(),
) {
    /** This span as the port's record, under the resource's [service], [host] and [cluster]. */
    fun toRecord(
        service: String,
        host: String?,
        cluster: String?,
    ): SpanRecord =
        SpanRecord(
            spanId = TempoTraceResponse.hex(spanId),
            parentSpanId = parentSpanId?.takeIf { it.isNotEmpty() }?.let(TempoTraceResponse::hex),
            service = service,
            operation = name,
            start = Instant.EPOCH.plusNanos(startTimeUnixNano.toLong()),
            end = Instant.EPOCH.plusNanos(endTimeUnixNano.toLong()),
            error = status.isError(),
            host = host,
            cluster = cluster,
            attributes = attributes.associate { it.key to it.text() },
        )
}

/** An OTLP span status; [code] is the enum name or its number, absent when unset. */
@Serializable
data class TempoOtlpStatus(
    val code: JsonPrimitive? = null,
) {
    /** True for the error code, by name or by number. */
    fun isError(): Boolean = code?.content in ERROR_CODES

    private companion object {
        val ERROR_CODES = setOf("STATUS_CODE_ERROR", "2")
    }
}

/**
 * An OTLP attribute. [value] holds one typed field (`stringValue`, `intValue`, `doubleValue`,
 * `boolValue`, `arrayValue`, `kvlistValue` or `bytesValue`).
 */
@Serializable
data class TempoKeyValue(
    val key: String,
    val value: JsonObject = JsonObject(emptyMap()),
) {
    /** The value as text: a scalar's content, or a list or map as its JSON. */
    fun text(): String =
        when (val typed = value.values.firstOrNull()) {
            null -> ""
            is JsonPrimitive -> typed.content
            else -> typed.toString()
        }
}
