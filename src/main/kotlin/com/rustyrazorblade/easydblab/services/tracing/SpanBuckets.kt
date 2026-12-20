package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.services.PromQueryResult

/**
 * The duration histogram of one group of spans, read from Prometheus bucket series.
 *
 * It is the one reader of a bucket series: the bounds come from the `le` labels, kept as the label
 * string (so the text can go back into a query) and as a number (`+Inf` is infinity), so a change
 * to the connector's buckets needs no change here. The counts are cumulative, as Prometheus
 * histograms are; a dip from mixed scrapes is flattened with a running max so they never fall. The
 * quantiles `tracing aggregate` adds will read the same [buckets].
 */
class SpanBuckets private constructor(
    /** The buckets, smallest bound first, with monotonic cumulative counts. */
    val buckets: List<Bucket>,
    /** The value of the label the spans were grouped by, or null when they were not grouped. */
    val group: String?,
) {
    /** One bucket: spans lasting at most [bound], counted cumulatively in [cumulative]. */
    data class Bucket(
        val le: String,
        val bound: Double,
        val cumulative: Double,
    )

    /** How many spans the group holds: the `+Inf` bucket, or 0 when the series has none. */
    val count: Double = buckets.lastOrNull { it.bound == Double.POSITIVE_INFINITY }?.cumulative ?: 0.0

    /**
     * How many spans fell in a bucket whose upper bound is at or above [bound]: [count] minus the
     * cumulative count of the largest bucket whose bound is strictly below [bound]. A span in the
     * bucket `le=b` lasted at most `b`, so with [bound] a bucket bound this is exact at bucket
     * granularity: it holds every span longer than the bucket below it.
     */
    fun countAtOrAbove(bound: Double): Double {
        val below = buckets.lastOrNull { it.bound < bound }?.cumulative ?: 0.0
        return (count - below).coerceAtLeast(0.0)
    }

    companion object {
        private const val LE_LABEL = "le"
        private const val POSITIVE_INFINITY_LABEL = "+Inf"

        /**
         * The buckets of one group from its query [results]. A series with no `le`, an `le` that is
         * not a number, or no finite value gives no bucket. [group] is the value the spans were grouped by.
         */
        fun from(
            results: List<PromQueryResult>,
            group: String? = null,
        ): SpanBuckets =
            of(results.mapNotNull { result -> result.metric[LE_LABEL]?.let { le -> result.numericValue()?.let { le to it } } }, group)

        /** The buckets from `(le label, cumulative value)` pairs, in any order, of the spans grouped by [group]. */
        fun of(
            samples: List<Pair<String, Double>>,
            group: String? = null,
        ): SpanBuckets {
            val sorted = samples.mapNotNull { (le, value) -> boundOf(le)?.let { Triple(le, it, value) } }.sortedBy { it.second }
            var runningMax = 0.0
            val buckets =
                sorted.map { (le, bound, value) ->
                    runningMax = maxOf(runningMax, value)
                    Bucket(le, bound, runningMax)
                }
            return SpanBuckets(buckets, group)
        }

        private fun boundOf(le: String): Double? =
            when (le) {
                POSITIVE_INFINITY_LABEL -> Double.POSITIVE_INFINITY
                else -> le.toDoubleOrNull()
            }
    }
}

/**
 * A duration read from a histogram: a value inside the finite buckets, or one above the top
 * bucket, whose value the histogram cannot tell. Kept apart so the second never prints as a number.
 */
sealed interface SpanDuration {
    /** A duration of [ms] milliseconds, at or below the top finite bucket. */
    data class Within(
        val ms: Double,
    ) : SpanDuration

    /** A duration above the top finite bucket bound [topMs] (it prints as `>10s` for a 10 s top bucket). */
    data class AboveTop(
        val topMs: Double,
    ) : SpanDuration
}
