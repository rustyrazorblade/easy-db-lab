package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.common.TimeWindow
import java.time.Instant

/**
 * Reads the counts and duration histograms the collector derives from spans, for the `tracing`
 * commands: which services sent spans in a window, and how long their spans took.
 *
 * The port names no backend and no query language, so a command depends only on it and its tests
 * use a plain fake. The adapter that reads the span metrics from the metrics store lives beside
 * that store (`mimir/MimirSpanMetricsReader`). A failure is a
 * [com.rustyrazorblade.easydblab.services.TraceSearchException] when the backend answered with an
 * error or did not answer in time, and an [IllegalArgumentException] when the window is too short
 * to count. A failure of [aggregate]'s exemplar lookup, after its histograms were read, is that
 * failure wrapped in [SpanExemplarLookupFailed], so the user can tell which read failed.
 */
interface SpanMetricsReader {
    /** Every service of [cluster] that sent spans in [window], busiest first, each with its operations busiest first. */
    fun services(
        cluster: String,
        window: TimeWindow,
    ): Result<List<ServiceSpans>>

    /**
     * The duration histograms of the spans [query] selects: one [SpanBuckets] without
     * [BucketQuery.by], or one per value of that label with it (its [SpanBuckets.group]). No span
     * in the window gives an empty list.
     */
    fun buckets(query: BucketQuery): Result<List<SpanBuckets>>

    /**
     * One [AggregateGroup] per value of [AggregateQuery.by] among the spans of the service in the
     * window, each with its histogram, its error count and its slowest exemplar. A group with no
     * span in the window is left out; no span at all gives an empty list.
     */
    fun aggregate(query: AggregateQuery): Result<List<AggregateGroup>>
}

/** How many spans one operation (span name) of a service sent in a window. */
data class OperationSpans(
    val operation: String,
    val spanCount: Long,
)

/** How many spans one [service] sent in a window ([spanCount]), and its [operations], busiest first. */
data class ServiceSpans(
    val service: String,
    val spanCount: Long,
    val operations: List<OperationSpans>,
)

/**
 * A span label the duration histograms can be split by, each a dimension the collector's
 * `span_metrics` connector writes. [option] is the value `tracing aggregate --by` takes.
 */
enum class SpanGrouping(
    val option: String,
) {
    /** The span's name. */
    OPERATION("operation"),

    /** The span's status code (`STATUS_CODE_OK`, `STATUS_CODE_ERROR`, `STATUS_CODE_UNSET`). */
    STATUS("status"),

    /** The span's `http.method` attribute. */
    METHOD("method"),

    /** The span's `http.route` attribute. */
    ROUTE("route"),

    /** The span's `http.status_code` attribute. */
    HTTP_STATUS("http-status"),

    /** The span's `db.system` attribute. */
    DB_SYSTEM("db-system"),

    /** The `host.name` of the span's resource. */
    HOST("host"),
}

/** Which spans `tracing aggregate` reads: those of [service] in [cluster] over [window], one group per value of [by]. */
data class AggregateQuery(
    val cluster: String,
    val service: String,
    val window: TimeWindow,
    val by: SpanGrouping = SpanGrouping.OPERATION,
)

/**
 * One group of an aggregate: the spans whose [by][AggregateQuery.by] label is [key] ([NO_VALUE]
 * when the series has no such label). [buckets] is the group's duration histogram summed over
 * status, [errorCount] how many of its spans had the error status, and [exemplar] its slowest
 * sampled span, or null when the metrics store holds none for the group.
 */
data class AggregateGroup(
    val key: String,
    val buckets: SpanBuckets,
    val errorCount: Double,
    val exemplar: SpanExemplar?,
) {
    companion object {
        /** The key of the group of spans that have no value for the label. */
        const val NO_VALUE = "(none)"
    }
}

/** A sampled span the metrics store keeps beside a bucket: its trace, how long it took, and when. */
data class SpanExemplar(
    /** The trace ID as 32 lowercase hex digits, the form `tracing get` takes. */
    val traceId: String,
    val durationMs: Double,
    val time: Instant,
)

/**
 * Which spans' duration histograms to read: those of [service] in [cluster] over [window],
 * narrowed to [operation] and [host] when set, and split by [by] when set.
 */
data class BucketQuery(
    val cluster: String,
    val service: String,
    val window: TimeWindow,
    val operation: String? = null,
    val host: String? = null,
    val by: SpanGrouping? = null,
)

/**
 * The exemplar lookup of [SpanMetricsReader.aggregate] failed with [cause], after the histograms
 * were read. Kept apart from a failure of the histogram read, which [cause] alone would read as,
 * so the message names the lookup that failed.
 */
class SpanExemplarLookupFailed(
    override val cause: Throwable,
) : Exception("span exemplar lookup failed: ${cause.message}", cause)
