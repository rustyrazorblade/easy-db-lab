package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.common.TimeWindow

/**
 * Reads the counts and duration histograms the collector derives from spans, for the `tracing`
 * commands: which services sent spans in a window, and how long their spans took.
 *
 * The port names no backend and no query language, so a command depends only on it and its tests
 * use a plain fake. The adapter that reads the span metrics from the metrics store lives beside
 * that store (`mimir/MimirSpanMetricsReader`). A failure is a
 * [com.rustyrazorblade.easydblab.services.TraceSearchException] when the backend answered with an
 * error or did not answer in time, and an [IllegalArgumentException] when the window is too short
 * to count.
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

/** A span label the duration histograms can be split by. */
enum class SpanGrouping {
    /** The span's name. */
    OPERATION,

    /** The `host.name` of the span's resource. */
    HOST,
}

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
