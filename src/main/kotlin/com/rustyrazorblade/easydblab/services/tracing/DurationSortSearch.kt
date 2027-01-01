package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.TraceSummary
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * How a `--sort duration` search ended, so the command can say which traces it printed.
 */
sealed interface SlowestOutcome {
    /** How many traces the last search returned; [Constants.Tracing.DURATION_SORT_SAMPLE] or more is a sample. */
    val found: Int

    /** The last search ran [step] and returned [found] traces. */
    data class Searched(
        val step: FloorStep,
        override val found: Int,
    ) : SlowestOutcome

    /** The user's own query ran once, with no floor, and returned [found] traces. */
    data class Native(
        override val found: Int,
    ) : SlowestOutcome

    /**
     * The deadline ended the search after [searches] searches, the last above [floor], which
     * returned [found] traces: fewer than asked for, and the lower floors were not searched.
     */
    data class Stopped(
        val searches: Int,
        val floor: Duration,
        override val found: Int,
    ) : SlowestOutcome
}

/** The span-duration buckets a `--sort duration` search needs could not be read; [cause] says why, naming the backend. */
class SpanBucketsUnavailable(
    override val cause: Throwable,
) : Exception("span-duration buckets unavailable: ${cause.message}", cause)

/**
 * Search [step] of [steps] (above [floor], or with none) failed with [cause] after an earlier search had
 * finished: the earlier results are not printed, so the failure names the step and its floor.
 */
class SearchStepFailed(
    val step: Int,
    val steps: Int,
    val floor: Duration?,
    override val cause: Throwable,
) : Exception("search $step of $steps failed: ${cause.message}", cause)

/**
 * The slowest traces a `--sort duration` search found: [result] holds them slowest first, at
 * most the limit, with the bytes every search read, and [outcome] says how they were found.
 */
data class SlowestTraces(
    val result: TraceSearchResult,
    val outcome: SlowestOutcome,
)

/**
 * Finds the slowest traces of a search, for `tracing search --sort duration`.
 *
 * Tempo cannot order by duration, so a filter search reads the span-duration buckets of the spans
 * it selects ([SpanMetricsReader.buckets], by `--operation` and `--host`), takes the floors from
 * [DurationFloor], and searches above each in order, asking for
 * [Constants.Tracing.DURATION_SORT_SAMPLE] traces with no order hint, until one finds `limit`. At
 * most 3 searches share one deadline of [Constants.Tracing.SEARCH_TIMEOUT] measured on [clock],
 * and each is given the time left; at the deadline (no time left, or a search that timed out after
 * an earlier one finished) it keeps what the last finished search found. A native query has no
 * floor and runs once. A failed bucket read is a [SpanBucketsUnavailable] failure, and a failed
 * search with no finished one before it is the search's own failure.
 */
class DurationSortSearch(
    private val traces: TraceQueryService,
    private val spanMetrics: SpanMetricsReader,
    private val clock: Clock,
) {
    /**
     * The slowest [limit] traces [criteria] matches in [window]. A filter whose errors or
     * attributes narrow it past what span metrics count needs more spans above its first floor.
     *
     * @throws IllegalArgumentException when [limit] is not in 1..[Constants.Tracing.DURATION_SORT_SAMPLE].
     */
    fun search(
        criteria: TraceCriteria,
        window: TimeWindow,
        limit: Int,
    ): Result<SlowestTraces> {
        require(limit in 1..Constants.Tracing.DURATION_SORT_SAMPLE) {
            "--sort duration takes a --limit of 1 to ${Constants.Tracing.DURATION_SORT_SAMPLE}, not $limit"
        }
        return when (criteria) {
            is TraceCriteria.Native ->
                traces
                    .search(sampleRequest(criteria, window, Constants.Tracing.SEARCH_TIMEOUT))
                    .map { slowest(it, limit, SlowestOutcome.Native(it.traces.size)) }
            is TraceCriteria.Filter -> {
                val buckets =
                    spanMetrics
                        .buckets(bucketQuery(criteria, window))
                        .getOrElse { return Result.failure(SpanBucketsUnavailable(it)) }
                val steps =
                    DurationFloor.steps(
                        buckets.firstOrNull(),
                        limit,
                        narrowed = criteria.errorsOnly || criteria.attributes.isNotEmpty(),
                        minDuration = criteria.minDuration,
                        maxDuration = criteria.maxDuration,
                    )
                Floors(criteria, window, limit, steps).run()
            }
        }
    }

    /** One run of the [steps] of a filter search, under one deadline that starts now. */
    private inner class Floors(
        private val filter: TraceCriteria.Filter,
        private val window: TimeWindow,
        private val limit: Int,
        private val steps: List<FloorStep>,
    ) {
        private val deadline: Instant = clock.instant().plus(Constants.Tracing.SEARCH_TIMEOUT)

        /**
         * Searches each step in turn. Every step but the last has a floor, so a step after the
         * first always has a finished search above a floor to fall back on at the deadline.
         */
        fun run(): Result<SlowestTraces> {
            var bytes: Long? = null
            var last: Pair<FloorStep.Above, TraceSearchResult>? = null
            for ((index, step) in steps.withIndex()) {
                // Whole milliseconds: a request timeout under 1 ms is rejected by the HTTP client.
                val left = Duration.ofMillis(Duration.between(clock.instant(), deadline).toMillis())
                val finished = last
                if (finished != null && !left.isPositive) return Result.success(stopped(index, finished, bytes))
                val result =
                    traces.search(sampleRequest(filter.copy(minDuration = step.minDuration), window, left)).getOrElse { failure ->
                        return when {
                            finished == null -> Result.failure(failure)
                            failure is BackendReadException.TimedOut -> Result.success(stopped(index, finished, bytes))
                            else -> Result.failure(SearchStepFailed(index + 1, steps.size, step.minDuration, failure))
                        }
                    }
                bytes = sum(bytes, result.inspectedBytes)
                val done =
                    when (step) {
                        is FloorStep.NoFloor -> true
                        is FloorStep.Above -> {
                            last = step to result
                            result.traces.size >= limit
                        }
                    }
                if (done) {
                    val outcome = SlowestOutcome.Searched(step, result.traces.size)
                    return Result.success(slowest(result.copy(inspectedBytes = bytes), limit, outcome))
                }
            }
            error("the floor steps end with a search that has no floor: $steps")
        }

        private fun stopped(
            searches: Int,
            last: Pair<FloorStep.Above, TraceSearchResult>,
            bytes: Long?,
        ): SlowestTraces {
            val (step, result) = last
            val outcome = SlowestOutcome.Stopped(searches, step.floor, result.traces.size)
            return slowest(result.copy(inspectedBytes = bytes), limit, outcome)
        }
    }

    private fun sampleRequest(
        criteria: TraceCriteria,
        window: TimeWindow,
        timeout: Duration,
    ) = TraceSearchRequest(criteria, window, Constants.Tracing.DURATION_SORT_SAMPLE, TraceOrder.ANY, timeout)

    /**
     * The buckets of the spans [filter] selects, over [window] widened to at least
     * [Constants.Tracing.MIN_METRICS_WINDOW] before its end, the shortest window span metrics count.
     */
    private fun bucketQuery(
        filter: TraceCriteria.Filter,
        window: TimeWindow,
    ) = BucketQuery(
        cluster = filter.cluster,
        service = filter.service,
        window = TimeWindow(minOf(window.start, window.end.minus(Constants.Tracing.MIN_METRICS_WINDOW)), window.end),
        operation = filter.operation,
        host = filter.host,
    )

    private fun slowest(
        result: TraceSearchResult,
        limit: Int,
        outcome: SlowestOutcome,
    ): SlowestTraces = SlowestTraces(result.copy(traces = result.traces.sortedWith(SLOWEST_FIRST).take(limit)), outcome)

    private fun sum(
        a: Long?,
        b: Long?,
    ): Long? = if (a == null && b == null) null else (a ?: 0) + (b ?: 0)

    private companion object {
        val SLOWEST_FIRST: Comparator<TraceSummary> = compareByDescending<TraceSummary> { it.duration }.thenBy { it.traceId }
    }
}
