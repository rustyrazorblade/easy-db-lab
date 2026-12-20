package com.rustyrazorblade.easydblab.services.tracing.mimir

import com.rustyrazorblade.easydblab.services.ExemplarSeries
import com.rustyrazorblade.easydblab.services.PromQueryResult
import com.rustyrazorblade.easydblab.services.tracing.AggregateGroup
import com.rustyrazorblade.easydblab.services.tracing.SpanBuckets
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplar

/**
 * The parts of `tracing aggregate`'s read that turn Mimir's answers into groups: the bucket query's
 * series into [AggregateGroup]s, a group's buckets into the `le` values its exemplars sit on, and
 * the exemplar series into each group's slowest exemplar.
 */
internal object AggregateAssembly {
    private const val LE_LABEL = "le"
    private const val STATUS_CODE_LABEL = "status_code"
    private const val ERROR_STATUS = "STATUS_CODE_ERROR"
    private const val POSITIVE_INFINITY_LABEL = "+Inf"
    private const val TOP_BUCKETS = 2

    /** The group a series belongs to: its [label] value, or [AggregateGroup.NO_VALUE] when it has none. */
    fun keyOf(
        labels: Map<String, String>,
        label: String,
    ): String = labels[label].orEmpty().ifEmpty { AggregateGroup.NO_VALUE }

    /**
     * The groups of the bucket query's [results] (summed by `le`, `status_code` and [label]), by
     * key. A group with no span is left out.
     */
    fun groups(
        results: List<PromQueryResult>,
        label: String,
    ): List<AggregateGroup> =
        results
            .groupBy { keyOf(it.metric, label) }
            .toSortedMap()
            .map { (key, series) -> AggregateGroup(key, summedOverStatus(series, key), errorCount(series)) }
            .filter { it.buckets.count > 0.0 }

    /**
     * The `le` strings, as the bucket query returned them, of the two largest buckets of [buckets]
     * that hold a span of their own (a cumulative count above the bucket below it). An exemplar sits
     * on the bucket series that holds its value, so these are where the group's slowest exemplars are.
     */
    fun topBucketBounds(buckets: SpanBuckets): List<String> =
        buckets.buckets
            .mapIndexed { index, bucket -> bucket to bucket.cumulative - (buckets.buckets.getOrNull(index - 1)?.cumulative ?: 0.0) }
            .filter { (_, own) -> own > 0.0 }
            .takeLast(TOP_BUCKETS)
            .map { (bucket, _) -> bucket.le }

    /**
     * The histogram of [series], with the counts of one `le` from every status added. They are added
     * in the order of the status, not the order Mimir sent the series in, so the same answer always
     * gives the same float sums, and the `+Inf` bucket and the top finite bucket are summed alike.
     */
    private fun summedOverStatus(
        series: List<PromQueryResult>,
        key: String,
    ): SpanBuckets =
        series
            .sortedBy { it.metric[STATUS_CODE_LABEL].orEmpty() }
            .mapNotNull { result -> result.metric[LE_LABEL]?.let { le -> result.numericValue()?.let { le to it } } }
            .groupBy({ (le, _) -> le }, { (_, value) -> value })
            .map { (le, values) -> le to values.sum() }
            .let { SpanBuckets.of(it, key) }

    /** The spans with the error status: the `+Inf` bucket of every error series. */
    private fun errorCount(series: List<PromQueryResult>): Double =
        series
            .filter { it.metric[STATUS_CODE_LABEL] == ERROR_STATUS && it.metric[LE_LABEL] == POSITIVE_INFINITY_LABEL }
            .sumOf { it.numericValue() ?: 0.0 }

    /**
     * Each group's slowest exemplar among [series]: every series goes to the group its [label]
     * names, and the exemplar with the largest value (milliseconds) is that group's. An exemplar
     * whose value is NaN or infinite is no duration and is passed over (a NaN would rank above
     * every number).
     */
    fun slowestByGroup(
        series: List<ExemplarSeries>,
        label: String,
    ): Map<String, SpanExemplar> =
        series
            .flatMap { s -> s.exemplars.map { keyOf(s.labels, label) to it } }
            .groupBy({ (key, _) -> key }, { (_, exemplar) -> exemplar })
            .mapNotNull { (key, exemplars) ->
                exemplars
                    .filter { it.value.isFinite() }
                    .maxByOrNull { it.value }
                    ?.let { key to SpanExemplar(it.traceId, it.value, it.time) }
            }.toMap()
}
