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
 * [com.rustyrazorblade.easydblab.services.BackendReadException] when the backend answered with an
 * error or did not answer in time, and an [IllegalArgumentException] when the window is too short
 * to count. A failure of [exemplars] is that failure wrapped in [SpanExemplarLookupFailed], so the
 * user can tell it from a failure of the histogram read.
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
     * window, each with its histogram and its error count. A group with no span in the window is
     * left out; no span at all gives an empty list. The exemplars are a separate read, [exemplars],
     * so a caller asks for them only for the groups it shows.
     */
    fun aggregate(query: AggregateQuery): Result<List<AggregateGroup>>

    /**
     * The slowest exemplar the metrics store holds for each of [groups], read by [aggregate] for
     * [query], by [AggregateGroup.key]. Only those groups are asked for, and only they are in the
     * map; a group the store holds no exemplar for is left out. No group asks the store nothing.
     */
    fun exemplars(
        query: AggregateQuery,
        groups: List<AggregateGroup>,
    ): Result<Map<String, SpanExemplar>>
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
 * One group of an aggregate: the spans whose [by][AggregateQuery.by] label is [key] ([NO_VALUE], the
 * empty string, when the series has no such label: Prometheus reads an empty label value as no label,
 * so it cannot collide with a real value). [buckets] is the group's duration histogram summed over
 * status, and [errorCount] how many of its spans had the error status.
 */
data class AggregateGroup(
    val key: String,
    val buckets: SpanBuckets,
    val errorCount: Double,
) {
    companion object {
        /** The key of the group of spans that have no value for the label. */
        const val NO_VALUE = ""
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
 * The exemplar lookup, [SpanMetricsReader.exemplars], failed with [cause], after the histograms
 * were read. Kept apart from a failure of the histogram read, which [cause] alone would read as,
 * so the message names the lookup that failed.
 */
class SpanExemplarLookupFailed(
    override val cause: Throwable,
) : Exception("span exemplar lookup failed: ${cause.message}", cause)
