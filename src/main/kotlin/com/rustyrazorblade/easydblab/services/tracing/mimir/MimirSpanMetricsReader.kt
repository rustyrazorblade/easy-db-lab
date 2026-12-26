package com.rustyrazorblade.easydblab.services.tracing.mimir

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Constants.Tracing.SpanMetrics
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.ExemplarSeries
import com.rustyrazorblade.easydblab.services.MimirQueryException
import com.rustyrazorblade.easydblab.services.MimirQueryService
import com.rustyrazorblade.easydblab.services.PromMatcher
import com.rustyrazorblade.easydblab.services.PromQl
import com.rustyrazorblade.easydblab.services.PromQueryResult
import com.rustyrazorblade.easydblab.services.PromSelector
import com.rustyrazorblade.easydblab.services.tracing.AggregateGroup
import com.rustyrazorblade.easydblab.services.tracing.AggregateQuery
import com.rustyrazorblade.easydblab.services.tracing.BucketQuery
import com.rustyrazorblade.easydblab.services.tracing.OperationSpans
import com.rustyrazorblade.easydblab.services.tracing.ServiceSpans
import com.rustyrazorblade.easydblab.services.tracing.SpanBuckets
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplar
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplarLookupFailed
import com.rustyrazorblade.easydblab.services.tracing.SpanGrouping
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.Duration
import kotlin.math.roundToLong

/**
 * [SpanMetricsReader] over the collector's `span_metrics` series in Mimir, through
 * [MimirQueryService].
 *
 * Every query is an instant query at the window's end over the window's length in whole
 * milliseconds, counted with [PromQl.windowCount] (so a series born in the window counts its first
 * flush), scoped to the cluster and to `source=""` (the collector's series, not the Tempo
 * generator's) and summed. [services] counts the duration histogram's `+Inf` bucket, the series
 * [buckets] and [aggregate] read, not the calls counter: the connector writes 0 as a new calls
 * series' first sample, where a new histogram series starts at its count, so a service whose spans
 * all came in one burst would read 0 on the counter until its second flush (issue 1377).
 * [services] and [buckets] keep only series above 0 ([NONZERO]);
 * [aggregate] keeps its empty buckets, which its quantiles interpolate from. [exemplars] reads
 * Mimir's exemplars of the same bucket series over the window. A window under a minute is refused
 * before Mimir is asked: the collector flushes every 15 s, and the count needs a sample in the
 * minute before the window.
 * Each call waits [Constants.Tracing.METRICS_TIMEOUT]. A failure from Mimir is a
 * [BackendReadException] naming Mimir, so the `tracing` commands print it as they print Tempo's.
 */
class MimirSpanMetricsReader(
    private val mimir: MimirQueryService,
) : SpanMetricsReader {
    override fun services(
        cluster: String,
        window: TimeWindow,
    ): Result<List<ServiceSpans>> =
        count(window) { length ->
            val selector =
                PromSelector(
                    SpanMetrics.BUCKET_METRIC,
                    scope(cluster) + PromMatcher.eq(SpanMetrics.LE_LABEL, SpanMetrics.POSITIVE_INFINITY_LABEL),
                )
            PromQl.sumBy(
                listOf(SpanMetrics.SERVICE_LABEL, SpanMetrics.SPAN_NAME_LABEL),
                PromQl.windowCount(selector, length),
            ) +
                NONZERO
        }.map(::servicesOf)

    override fun buckets(query: BucketQuery): Result<List<SpanBuckets>> {
        val groupLabel = query.by?.let(::labelOf)
        return count(query.window) { length ->
            PromQl.sumBy(
                listOfNotNull(SpanMetrics.LE_LABEL, groupLabel),
                PromQl.windowCount(bucketSelector(query), length),
            ) +
                NONZERO
        }.map { results -> bucketsOf(results, groupLabel) }
    }

    /** The one selector of the bucket series: cluster, service and scope, then the operation and host when set. */
    private fun bucketSelector(query: BucketQuery): PromSelector =
        PromSelector(
            SpanMetrics.BUCKET_METRIC,
            buildList {
                addAll(scope(query.cluster))
                add(PromMatcher.eq(SpanMetrics.SERVICE_LABEL, query.service))
                query.operation?.let { add(PromMatcher.eq(SpanMetrics.SPAN_NAME_LABEL, it)) }
                query.host?.let { add(PromMatcher.eq(SpanMetrics.HOST_LABEL, it)) }
            },
        )

    private fun scope(cluster: String): List<PromMatcher> =
        listOf(
            PromMatcher.eq(SpanMetrics.CLUSTER_LABEL, cluster),
            PromMatcher.eq(SpanMetrics.SOURCE_LABEL, ""),
        )

    private fun labelOf(grouping: SpanGrouping): String =
        when (grouping) {
            SpanGrouping.OPERATION -> SpanMetrics.SPAN_NAME_LABEL
            SpanGrouping.STATUS -> SpanMetrics.STATUS_CODE_LABEL
            SpanGrouping.METHOD -> SpanMetrics.HTTP_METHOD_LABEL
            SpanGrouping.ROUTE -> SpanMetrics.HTTP_ROUTE_LABEL
            SpanGrouping.HTTP_STATUS -> SpanMetrics.HTTP_STATUS_CODE_LABEL
            SpanGrouping.DB_SYSTEM -> SpanMetrics.DB_SYSTEM_LABEL
            SpanGrouping.HOST -> SpanMetrics.HOST_LABEL
        }

    override fun aggregate(query: AggregateQuery): Result<List<AggregateGroup>> {
        val label = labelOf(query.by)
        // No `> 0`: a bucket no span fell in must stay, because a quantile interpolates from the bound
        // of the bucket below it. Groups with no span are dropped from the answer in AggregateAssembly.
        return count(query.window) { length ->
            PromQl.sumBy(
                listOf(SpanMetrics.LE_LABEL, SpanMetrics.STATUS_CODE_LABEL, label).distinct(),
                PromQl.windowCount(aggregateSelector(query), length),
            )
        }.map { AggregateAssembly.groups(it, label) }
    }

    /**
     * The first call asks for the top buckets of [groups] only, which keeps most of Mimir's exemplar
     * ring out of the answer. A group takes from that answer only the series on its own top buckets,
     * because another group's top bucket can be a low bucket of this one. The ring is a sample, so a
     * group may have none there; the groups left are asked once more in one call, named by their
     * label value and with no bucket filter, so the retry never fetches the whole ring. A series of
     * a group not in [groups] is passed over.
     */
    override fun exemplars(
        query: AggregateQuery,
        groups: List<AggregateGroup>,
    ): Result<Map<String, SpanExemplar>> {
        if (groups.isEmpty()) return Result.success(emptyMap())
        val label = labelOf(query.by)
        val selector = aggregateSelector(query)
        val keys = groups.map { it.key }
        val topBounds = groups.associate { it.key to AggregateAssembly.topBucketBounds(it.buckets).toSet() }
        val topBuckets = PromMatcher.re(SpanMetrics.LE_LABEL, PromQl.regexAlternation(topBounds.values.flatten().distinct()))
        val first =
            exemplarSeries(selector.with(topBuckets), query.window)
                .getOrElse { return Result.failure(it) }
                .filter { series ->
                    series.labels[SpanMetrics.LE_LABEL] in
                        topBounds[AggregateAssembly.keyOf(series.labels, label)].orEmpty()
                }.let { AggregateAssembly.slowestByGroup(it, label) }
        val missing = keys.filter { it !in first }
        if (missing.isEmpty()) return Result.success(first)
        return exemplarSeries(selector.with(groupMatcher(label, missing)), query.window)
            .map { series -> first + AggregateAssembly.slowestByGroup(series, label).filterKeys { key -> key in missing } }
    }

    /** The bucket series of the aggregate's service: [bucketSelector] with no operation or host. */
    private fun aggregateSelector(query: AggregateQuery): PromSelector =
        bucketSelector(BucketQuery(query.cluster, query.service, query.window))

    /** A matcher on [label] that matches exactly the groups [keys], the [AggregateGroup.NO_VALUE] group being the series with no value. */
    private fun groupMatcher(
        label: String,
        keys: List<String>,
    ): PromMatcher {
        val named = keys.filter { it != AggregateGroup.NO_VALUE }
        return when {
            named.isEmpty() -> PromMatcher.eq(label, "")
            named.size == keys.size -> PromMatcher.re(label, PromQl.regexAlternation(named))
            else -> PromMatcher.re(label, PromQl.regexAlternation(named) + "|")
        }
    }

    private fun exemplarSeries(
        selector: PromSelector,
        window: TimeWindow,
    ): Result<List<ExemplarSeries>> =
        mimir.exemplars(selector, window, Constants.Tracing.METRICS_TIMEOUT).let { result ->
            result.exceptionOrNull()?.let { Result.failure(SpanExemplarLookupFailed(searchFailure(it, selector.render()))) } ?: result
        }

    /**
     * Runs the query [promql] builds for the window's length, at the window's end, or refuses a
     * window under [Constants.Tracing.MIN_METRICS_WINDOW] without asking Mimir. The PromQL is
     * built outside the failure mapping, so a rendering error is not shown as a Mimir failure.
     */
    private fun count(
        window: TimeWindow,
        promql: (Duration) -> String,
    ): Result<List<PromQueryResult>> {
        val length = Duration.between(window.start, window.end)
        if (length < Constants.Tracing.MIN_METRICS_WINDOW) {
            return Result.failure(
                IllegalArgumentException(
                    "Span counts need a window of at least ${Constants.Tracing.MIN_METRICS_WINDOW.toMinutes()}m, " +
                        "because the collector sends span metrics every ${Constants.Tracing.SPAN_METRICS_FLUSH_INTERVAL.seconds}s; " +
                        "this window is ${length.toMillis()}ms. Use a longer --since.",
                ),
            )
        }
        val query = promql(length)
        val result = mimir.query(query, at = window.end, timeout = Constants.Tracing.METRICS_TIMEOUT)
        val failure = result.exceptionOrNull() ?: return result
        return Result.failure(searchFailure(failure, query))
    }

    /**
     * [failure] as the [BackendReadException] that names Mimir. An [InterruptedIOException] other
     * than a timeout is the user stopping the command: it is not a result, so it is thrown with
     * the thread's interrupt flag set. Any other failure is not Mimir's and passes through.
     */
    private fun searchFailure(
        failure: Throwable,
        query: String,
    ): Throwable =
        when (failure) {
            // SocketTimeoutException is an InterruptedIOException, so it must stay first.
            is SocketTimeoutException -> BackendReadException.TimedOut(BACKEND, Constants.Tracing.BACKEND_READ, failure)
            is InterruptedIOException -> {
                Thread.currentThread().interrupt()
                throw failure
            }
            is IOException -> BackendReadException.Unreachable(BACKEND, Constants.Tracing.BACKEND_READ, failure)
            is MimirQueryException.Refused ->
                when {
                    failure.status == Constants.HttpStatus.GATEWAY_TIMEOUT || failure.errorType == TIMEOUT_ERROR_TYPE ->
                        BackendReadException.TimedOut(BACKEND, Constants.Tracing.BACKEND_READ, failure)
                    else ->
                        BackendReadException.BackendError(
                            BACKEND,
                            Constants.Tracing.BACKEND_READ,
                            failure.status,
                            failure.firstLine,
                            query,
                        )
                }
            is MimirQueryException.Unreadable ->
                BackendReadException.BadResponse(
                    BACKEND,
                    Constants.Tracing.BACKEND_READ,
                    failure.status,
                    failure.firstLine,
                    failure,
                )
            else -> failure
        }

    private fun servicesOf(results: List<PromQueryResult>): List<ServiceSpans> =
        results
            .mapNotNull { result ->
                result.numericValue()?.let { value ->
                    Triple(
                        result.metric[SpanMetrics.SERVICE_LABEL].orEmpty(),
                        result.metric[SpanMetrics.SPAN_NAME_LABEL].orEmpty(),
                        value.roundToLong(),
                    )
                }
            }.groupBy({ (service, _, _) -> service }, { (_, operation, count) -> OperationSpans(operation, count) })
            .map { (service, operations) ->
                ServiceSpans(service, operations.sumOf { it.spanCount }, operations.sortedWith(BUSIEST_OPERATION_FIRST))
            }.sortedWith(compareByDescending<ServiceSpans> { it.spanCount }.thenBy { it.service })

    private fun bucketsOf(
        results: List<PromQueryResult>,
        groupLabel: String?,
    ): List<SpanBuckets> =
        when (groupLabel) {
            null -> listOf(SpanBuckets.from(results)).filter { it.buckets.isNotEmpty() }
            else ->
                results
                    .groupBy { it.metric[groupLabel].orEmpty() }
                    .toSortedMap()
                    .map { (group, series) -> SpanBuckets.from(series, group) }
                    .filter { it.buckets.isNotEmpty() }
        }

    private companion object {
        const val BACKEND = "Mimir"

        /**
         * The one check that drops a series with no new span in the window. A count above 0 is at
         * least 1, because `increase` only extrapolates outward, so no client filter is needed.
         */
        const val NONZERO = " > 0"
        const val TIMEOUT_ERROR_TYPE = "timeout"

        val BUSIEST_OPERATION_FIRST: Comparator<OperationSpans> =
            compareByDescending<OperationSpans> { it.spanCount }.thenBy { it.operation }
    }
}
