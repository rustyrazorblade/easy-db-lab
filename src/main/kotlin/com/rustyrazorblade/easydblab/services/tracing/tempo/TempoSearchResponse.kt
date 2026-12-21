package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.TraceSummary
import com.rustyrazorblade.easydblab.services.tracing.TraceIds
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant

/**
 * The body of Tempo's `/api/search` answer, as Tempo 3.0.3 sends it, and its mapping to the
 * port's [TraceSearchResult].
 *
 * What the pinned image does, and this mapping undoes: it strips a trace ID's leading zeros, it
 * leaves `durationMs` out for a trace under 1 ms, it names a missing root span with a literal
 * placeholder, and it sends `metrics.inspectedBytes` as a string. Unknown fields are ignored.
 */
@Serializable
data class TempoSearchResponse(
    val traces: List<TempoTrace> = emptyList(),
    val metrics: TempoSearchMetrics? = null,
) {
    /** The traces as summaries, in Tempo's order, with the bytes Tempo read. */
    fun toResult(): TraceSearchResult =
        TraceSearchResult(
            traces = traces.map { it.toSummary() },
            inspectedBytes = metrics?.inspectedBytes?.toLongOrNull(),
        )

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        /** Decodes [body], an `/api/search` answer. */
        fun parse(body: String): TempoSearchResponse = JSON.decodeFromString(serializer(), body)
    }
}

/** One trace of a [TempoSearchResponse]. */
@Serializable
data class TempoTrace(
    @SerialName("traceID") val traceId: String,
    val rootServiceName: String? = null,
    val rootTraceName: String? = null,
    val startTimeUnixNano: String,
    val durationMs: Long? = null,
    val spanSet: TempoSpanSet? = null,
    val spanSets: List<TempoSpanSet> = emptyList(),
    val serviceStats: Map<String, TempoServiceStats>? = null,
) {
    /** This trace as the port's summary. */
    fun toSummary(): TraceSummary {
        val sets = spanSets.ifEmpty { listOfNotNull(spanSet) }
        val rootReceived = rootServiceName != ROOT_NOT_RECEIVED
        return TraceSummary(
            traceId = TraceIds.normalize(traceId),
            start = Instant.EPOCH.plusNanos(startTimeUnixNano.toLong()),
            rootService = rootServiceName?.takeIf { rootReceived },
            rootOperation = rootTraceName?.takeIf { rootReceived },
            duration = durationMs?.let(Duration::ofMillis) ?: Duration.ZERO,
            spanCount = serviceStats?.values?.sumOf { it.spanCount },
            errorSpanCount = serviceStats?.values?.sumOf { it.errorCount },
            hosts = sets.flatMap { it.spans }.mapNotNull { it.host() }.distinct(),
            moreHosts = sets.any { it.matched > it.spans.size },
        )
    }

    private companion object {
        /** What Tempo names the root service of a trace whose root span it has not stored yet. */
        const val ROOT_NOT_RECEIVED = "<root span not yet received>"
    }
}

/** The matched spans Tempo returned for one spanset, and how many it [matched] in all. */
@Serializable
data class TempoSpanSet(
    val spans: List<TempoSpan> = emptyList(),
    val matched: Int = 0,
)

/** One matched span, with the attributes the query selected. */
@Serializable
data class TempoSpan(
    @SerialName("spanID") val spanId: String,
    val attributes: List<TempoAttribute> = emptyList(),
) {
    /** The span's selected `host.name`, or null when it has none. */
    fun host(): String? = attributes.firstOrNull { it.key == HOST_NAME }?.value?.stringValue

    private companion object {
        const val HOST_NAME = "host.name"
    }
}

/** A selected attribute of a [TempoSpan]. */
@Serializable
data class TempoAttribute(
    val key: String,
    val value: TempoAttributeValue,
)

/** An attribute value; only the string form is read. */
@Serializable
data class TempoAttributeValue(
    val stringValue: String? = null,
)

/** A service's spans in one trace; Tempo leaves [errorCount] out when it is 0. */
@Serializable
data class TempoServiceStats(
    val spanCount: Int = 0,
    val errorCount: Int = 0,
)

/** How much Tempo read for the search; it sends [inspectedBytes] as a string. */
@Serializable
data class TempoSearchMetrics(
    val inspectedBytes: String? = null,
)
