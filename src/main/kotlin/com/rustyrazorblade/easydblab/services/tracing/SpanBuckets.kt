package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.common.Constants.Tracing.SpanMetrics
import com.rustyrazorblade.easydblab.services.PromQueryResult

/**
 * The duration histogram of one group of spans, read from Prometheus bucket series.
 *
 * It is the one reader of a bucket series: the bounds come from the `le` labels, kept as the label
 * string (so the text can go back into a query) and as a number (`+Inf` is infinity), so a change
 * to the connector's buckets needs no change here. The counts are cumulative, as Prometheus
 * histograms are; a dip from mixed scrapes is flattened with a running max so they never fall.
 * Each bucket's count is a float sum (over query shards and statuses), so two buckets that hold
 * the same spans can differ in the last bits; a rise of less than a relative 1e-12 over the bucket
 * below is no rise, as in Prometheus, so such a bucket holds no span of its own.
 * `tracing aggregate` reads its percentiles from [quantile] and its max bucket from [maxBucket], both
 * over the same [buckets].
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

    /** The buckets with a finite bound: every bucket but `+Inf`, smallest first. */
    private val finiteBuckets: List<Bucket> = buckets.filter { it.bound.isFinite() }

    /** The largest finite bound, which a duration in `+Inf` is reported above; null with no finite bucket. */
    private val topBound: Double? = finiteBuckets.lastOrNull()?.bound

    /**
     * The bucket that holds every span: the smallest bound whose cumulative count reaches [count], as
     * [SpanDuration.Within], or [SpanDuration.AboveTop] when only `+Inf` reaches it. Null when the
     * group holds no span or the series has no finite bucket.
     */
    val maxBucket: SpanDuration? =
        topBound?.takeIf { count > 0.0 }?.let { top ->
            finiteBuckets
                .firstOrNull { it.cumulative >= count }
                ?.let { SpanDuration.Within(it.bound) }
                ?: SpanDuration.AboveTop(top)
        }

    /**
     * The [q] quantile of the span durations, by Prometheus `histogram_quantile`'s rule for classic
     * histograms (`BucketQuantile` in `promql/quantile.go`), so it equals that function's result for
     * every rank below the `+Inf` bucket.
     *
     * The rank is `q × count`. The value lies in the first finite bucket whose cumulative count
     * reaches the rank, interpolated linearly from the bucket's lower bound (the bound below it, or 0
     * for the first bucket) to its upper bound. Empty buckets before it are passed over, and when
     * several buckets share the rank's cumulative count the first of them is taken, as Prometheus's
     * binary search does. A first bucket whose bound is 0 or less gives that bound, as in Prometheus.
     *
     * Where this differs from Prometheus, it is on purpose:
     * - A rank in `+Inf` gives [SpanDuration.AboveTop] with the top finite bound. Prometheus returns
     *   the top finite bound itself, which reads as an exact duration.
     * - Null where Prometheus returns NaN: a count of 0, or no finite bucket.
     * - Rank 0 in an empty first bucket gives 0; Prometheus divides 0 by 0 there and returns NaN.
     * - [q] outside 0..1, or NaN, is a caller bug and throws; Prometheus returns -Inf, +Inf or NaN.
     * - Prometheus also merges buckets with the same bound. That does not occur in a `sum by (le)`
     *   result, so it is not done here. The relative 1e-12 rule is done, in [of].
     *
     * @throws IllegalArgumentException when [q] is not within 0..1.
     */
    fun quantile(q: Double): SpanDuration? {
        require(q in 0.0..1.0) { "A quantile must be within 0..1, was $q" }
        val top = topBound?.takeIf { count > 0.0 } ?: return null
        val rank = q * count
        val index = finiteBuckets.indexOfFirst { it.cumulative >= rank }
        return when {
            index < 0 -> SpanDuration.AboveTop(top)
            index == 0 && finiteBuckets[0].bound <= 0.0 -> SpanDuration.Within(finiteBuckets[0].bound)
            else -> SpanDuration.Within(interpolate(finiteBuckets[index], finiteBuckets.getOrNull(index - 1), rank))
        }
    }

    /** The point [rank] reaches in [bucket], linearly from [below]'s bound (or 0) to the bucket's bound. */
    private fun interpolate(
        bucket: Bucket,
        below: Bucket?,
        rank: Double,
    ): Double {
        val start = below?.bound ?: 0.0
        val before = below?.cumulative ?: 0.0
        val inBucket = bucket.cumulative - before
        return when (inBucket) {
            0.0 -> start
            else -> start + (bucket.bound - start) * ((rank - before) / inBucket)
        }
    }

    companion object {
        /**
         * The buckets of one group from its query [results]. A series with no `le`, an `le` that is
         * not a number, or no finite value gives no bucket. [group] is the value the spans were grouped by.
         */
        fun from(
            results: List<PromQueryResult>,
            group: String? = null,
        ): SpanBuckets =
            of(
                results.mapNotNull { result ->
                    result.metric[SpanMetrics.LE_LABEL]?.let { le ->
                        result.numericValue()?.let {
                            le to
                                it
                        }
                    }
                },
                group,
            )

        /**
         * The buckets from `(le label, cumulative value)` pairs, in any order, of the spans grouped by
         * [group]. A value below the bucket before it, or above it by less than a relative
         * [SMALL_DELTA] (float drift, as Prometheus's `ensureMonotonicAndIgnoreSmallDeltas` treats
         * it), takes that bucket's count.
         */
        fun of(
            samples: List<Pair<String, Double>>,
            group: String? = null,
        ): SpanBuckets {
            val sorted = samples.mapNotNull { (le, value) -> boundOf(le)?.let { Triple(le, it, value) } }.sortedBy { it.second }
            var runningMax = 0.0
            val buckets =
                sorted.map { (le, bound, value) ->
                    if (!isSmallRise(runningMax, value)) runningMax = maxOf(runningMax, value)
                    Bucket(le, bound, runningMax)
                }
            return SpanBuckets(buckets, group)
        }

        /** Whether [value] is above [previous] by less than a relative [SMALL_DELTA]: float drift, not a span. */
        private fun isSmallRise(
            previous: Double,
            value: Double,
        ): Boolean = value > previous && previous > 0.0 && (value - previous) < SMALL_DELTA * (value + previous)

        /** The relative difference below which two counts are the same, Prometheus's `smallDeltaTolerance`. */
        private const val SMALL_DELTA = 1e-12

        private fun boundOf(le: String): Double? =
            when (le) {
                SpanMetrics.POSITIVE_INFINITY_LABEL -> Double.POSITIVE_INFINITY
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
