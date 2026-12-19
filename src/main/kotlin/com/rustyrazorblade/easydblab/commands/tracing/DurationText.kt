package com.rustyrazorblade.easydblab.commands.tracing

import java.time.Duration
import java.util.Locale

/**
 * How the `tracing` commands print a span or trace duration: whole microseconds below 1 ms
 * (`850µs`), milliseconds with one decimal below 1 s (`12.5ms`), then seconds with two decimals
 * (`2.35s`). One unit per range keeps a column of durations readable at a glance.
 */
object DurationText {
    private const val NANOS_PER_MICRO = 1_000L
    private const val NANOS_PER_MILLI = 1_000_000.0
    private const val NANOS_PER_SECOND = 1_000_000_000.0
    private const val MILLIS_PER_SECOND = 1_000.0
    private val ONE_MILLI: Duration = Duration.ofMillis(1)
    private val ONE_SECOND: Duration = Duration.ofSeconds(1)

    /** [duration] in the unit its range uses. */
    fun format(duration: Duration): String {
        if (duration < ONE_MILLI) return "${duration.toNanos() / NANOS_PER_MICRO}µs"
        // Pick the unit after rounding, so 999.96ms prints as 1.00s and never as 1000.0ms.
        val millis = String.format(Locale.ROOT, "%.1f", duration.toNanos() / NANOS_PER_MILLI)
        return if (duration < ONE_SECOND && millis.toDouble() < MILLIS_PER_SECOND) {
            "${millis}ms"
        } else {
            String.format(Locale.ROOT, "%.2fs", duration.toNanos() / NANOS_PER_SECOND)
        }
    }
}
