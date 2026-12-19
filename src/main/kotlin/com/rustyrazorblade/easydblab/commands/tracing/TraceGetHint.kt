package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.common.Constants
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * The ready `tracing get` command a search or an aggregate prints under its rows, so the user can
 * open one trace without typing its window. The one formatter both share.
 *
 * The window reaches [MARGIN] before the trace starts and after it ends, and its ends are ISO-8601
 * UTC instants in whole seconds (rounded outward). An instant reads back the same in any zone and
 * on any day, where a local `HH:mm:ss` would be read as today and miss a trace from before midnight.
 */
object TraceGetHint {
    /** How far the printed window reaches past each end of the trace. */
    val MARGIN: Duration = Duration.ofMinutes(Constants.Tracing.GET_HINT_MARGIN_MINUTES)

    /** `easy-db-lab tracing get <traceId> --start <start> --end <end>` for a trace that began at [start] and lasted [duration]. */
    fun command(
        traceId: String,
        start: Instant,
        duration: Duration,
    ): String {
        val from = start.minus(MARGIN).truncatedTo(ChronoUnit.SECONDS)
        val to = roundUpToSecond(start.plus(duration).plus(MARGIN))
        return "easy-db-lab tracing get $traceId --start $from --end $to"
    }

    private fun roundUpToSecond(instant: Instant): Instant =
        instant.truncatedTo(ChronoUnit.SECONDS).let { whole -> if (whole == instant) whole else whole.plusSeconds(1) }
}
