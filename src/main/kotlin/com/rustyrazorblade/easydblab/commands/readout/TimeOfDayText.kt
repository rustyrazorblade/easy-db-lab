package com.rustyrazorblade.easydblab.commands.readout

import com.rustyrazorblade.easydblab.common.TimeWindow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * How the read-out commands (`tracing`, `profiling`) print a time inside a [window]: local `HH:mm:ss` in [zone], or
 * `MM-dd HH:mm:ss` when the window, or any of the [shown] times, spans more than one local date
 * there, so two rows from either side of midnight are never read as the same day. A trace can
 * start before the window it overlaps, so the rows' own dates count too.
 */
class TimeOfDayText(
    window: TimeWindow,
    private val zone: ZoneId,
    shown: List<Instant> = emptyList(),
) {
    private val formatter: DateTimeFormatter =
        when ((listOf(window.start, window.end) + shown).map { it.atZone(zone).toLocalDate() }.distinct().size) {
            1 -> TIME_ONLY
            else -> WITH_DATE
        }

    /** [instant] as a local time in the zone, with the date when the window or the rows need it. */
    fun format(instant: Instant): String = instant.atZone(zone).format(formatter)

    private companion object {
        val TIME_ONLY: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        val WITH_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
    }
}
