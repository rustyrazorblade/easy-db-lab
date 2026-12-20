package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.services.tracing.FloorStep
import com.rustyrazorblade.easydblab.services.tracing.SlowestOutcome
import java.time.Duration

/**
 * The footer of `tracing search --sort duration`: how many rows it prints, of how many traces,
 * above which floor, and whether that is every trace above the floor or a sample, so the user knows
 * how far to trust "slowest". A search that returns fewer traces than the sample holds every trace
 * above its floor; one that fills the sample is a sample.
 */
object SlowestFooter {
    private const val SAMPLE = Constants.Tracing.DURATION_SORT_SAMPLE

    /**
     * The footer for [outcome] with [shown] rows printed, or null when there are no rows and the
     * search ran to its end: the empty line says that alone.
     */
    fun of(
        outcome: SlowestOutcome,
        shown: Int,
    ): String? =
        when {
            outcome is SlowestOutcome.Stopped -> stopped(outcome)
            shown == 0 -> null
            else -> found(outcome, shown)
        }

    private fun stopped(outcome: SlowestOutcome.Stopped): String =
        "stopped at the ${Constants.Tracing.SEARCH_TIMEOUT.seconds}s search deadline " +
            "after ${outcome.searches} ${searches(outcome.searches)} at >= ${floor(outcome.floor)}"

    private fun found(
        outcome: SlowestOutcome,
        shown: Int,
    ): String {
        val sampled = outcome.found >= SAMPLE
        return when (outcome) {
            is SlowestOutcome.Searched ->
                when (val step = outcome.step) {
                    is FloorStep.Above ->
                        if (sampled) {
                            "slowest $shown of a sample of $SAMPLE traces >= ${floor(step.floor)}"
                        } else {
                            "slowest $shown of ${outcome.found} traces >= ${floor(step.floor)}"
                        }
                    is FloorStep.NoFloor ->
                        if (sampled) {
                            "slowest $shown of a sample of $SAMPLE traces; no floor"
                        } else {
                            "slowest $shown of ${outcome.found}; no floor"
                        }
                }
            is SlowestOutcome.Native ->
                if (sampled) {
                    "slowest $shown of a sample of $SAMPLE; no floor with --query"
                } else {
                    "slowest $shown of ${outcome.found}; no floor with --query"
                }
            is SlowestOutcome.Stopped -> error("a stopped search has its own footer")
        }
    }

    private fun searches(count: Int): String = if (count == 1) "search" else "searches"

    /** A floor as the bucket bound it came from, in the largest unit that holds it exactly: `800ms`, `2s`, `1400ms`. */
    fun floor(duration: Duration): String =
        UNITS.firstOrNull { (_, nanos) -> duration.toNanos() % nanos == 0L }?.let { (unit, nanos) -> "${duration.toNanos() / nanos}$unit" }
            ?: "${duration.toNanos()}ns"

    private val UNITS =
        listOf(
            "h" to Duration.ofHours(1).toNanos(),
            "m" to Duration.ofMinutes(1).toNanos(),
            "s" to Duration.ofSeconds(1).toNanos(),
            "ms" to Duration.ofMillis(1).toNanos(),
            "µs" to Constants.Time.NANOS_PER_MICRO,
        )
}
