package com.rustyrazorblade.easydblab.common

import java.time.Duration
import java.time.Instant

/**
 * A span of time, `[start, end]`, that a read command asks a backend about. The Loki port takes
 * one, so it lives with the neutral types; the parser that builds one from `--since`, `--start`
 * and `--end` is root's `TimeParser`.
 *
 * @property start the first instant, always before [end].
 * @property end the last instant.
 */
data class TimeWindow(
    val start: Instant,
    val end: Instant,
) {
    init {
        require(start.isBefore(end)) { "A time window must start before it ends: $start to $end" }
    }

    /** Whether [start] is in the whole second of [now] or after it, so the window holds no past data yet. */
    fun startsInOrAfterSecondOf(now: Instant): Boolean = start.epochSecond >= now.epochSecond

    companion object {
        /** The window of [length] that ends at [end]. */
        fun lastBefore(
            end: Instant,
            length: Duration,
        ): TimeWindow = TimeWindow(end.minus(length), end)
    }
}
