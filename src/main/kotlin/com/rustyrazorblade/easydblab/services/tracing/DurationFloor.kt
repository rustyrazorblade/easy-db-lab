package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.common.Constants
import java.time.Duration
import kotlin.math.roundToLong

/**
 * One search of `tracing search --sort duration`: the trace-duration bound it sends.
 *
 * A trace that holds a span of at least a floor lasts at least that floor, so a search above a
 * floor that returns fewer traces than its sample holds every trace above it.
 */
sealed interface FloorStep {
    /** The `traceDuration >=` bound the search sends, or null for none. */
    val minDuration: Duration?

    /** A search above [floor]: a bucket bound, or `--min-duration` when that is larger. */
    data class Above(
        val floor: Duration,
    ) : FloorStep {
        override val minDuration: Duration = floor
    }

    /** The last search: no floor from the buckets, only `--min-duration` when it is set. */
    data class NoFloor(
        override val minDuration: Duration?,
    ) : FloorStep
}

/**
 * Picks the floors `tracing search --sort duration` searches above, from the span-duration
 * buckets of the spans the search selects (filtered by `--operation` and `--host`).
 *
 * The candidates are each bucket's lower bound (the bound of the bucket below it), with the spans
 * above it, and only those at or below `--max-duration`. Step 1 is the highest candidate with at
 * least `--limit` spans above it, or [Constants.Tracing.DURATION_FLOOR_HEADROOM] × `--limit` when
 * the search narrows by what span metrics do not count (`--errors`, `--attr`). Step 2 is the highest
 * with that headroom × `--limit`, when it is lower. The last step has no floor. A floor no higher
 * than `--min-duration` adds nothing, so it is dropped; the steps are pure data, and the search
 * runs them in order and stops at the first that finds `--limit` traces.
 */
object DurationFloor {
    /** The span-metric bounds are milliseconds. */
    private const val NANOS_PER_MILLI = 1_000_000.0

    /**
     * The ordered steps for [buckets] (null when no span is in the window), at most 3, the last
     * always [FloorStep.NoFloor].
     *
     * @param limit how many traces to print.
     * @param narrowed whether `--errors` or `--attr` narrow the search past the buckets' labels.
     */
    fun steps(
        buckets: SpanBuckets?,
        limit: Int,
        narrowed: Boolean,
        minDuration: Duration?,
        maxDuration: Duration?,
    ): List<FloorStep> {
        val candidates = buckets?.let { candidates(it, maxDuration) }.orEmpty()
        val headroom = Constants.Tracing.DURATION_FLOOR_HEADROOM.toDouble() * limit
        val first = highest(candidates, if (narrowed) headroom else limit.toDouble())
        val second = highest(candidates, headroom)?.takeIf { first == null || it < first }
        val noFloor = minDuration ?: Duration.ZERO
        val floors =
            listOfNotNull(first, second)
                .map { maxOf(it, noFloor) }
                .filter { it > noFloor }
                .distinct()
        return floors.map { FloorStep.Above(it) } + FloorStep.NoFloor(minDuration)
    }

    /** Each finite lower bound of a bucket, at or below [maxDuration], with the spans above it. */
    private fun candidates(
        buckets: SpanBuckets,
        maxDuration: Duration?,
    ): List<Pair<Duration, Double>> =
        buckets.buckets
            .zipWithNext { lower, upper -> durationOf(lower.bound) to buckets.countAtOrAbove(upper.bound) }
            .filter { (floor, _) -> maxDuration == null || floor <= maxDuration }

    private fun highest(
        candidates: List<Pair<Duration, Double>>,
        spans: Double,
    ): Duration? = candidates.filter { (_, above) -> above >= spans }.maxOfOrNull { (floor, _) -> floor }

    private fun durationOf(millis: Double): Duration = Duration.ofNanos((millis * NANOS_PER_MILLI).roundToLong())
}
