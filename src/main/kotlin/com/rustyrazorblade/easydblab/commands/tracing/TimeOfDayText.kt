package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.common.TimeWindow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * How the `tracing` commands print a time inside a [window]: local `HH:mm:ss` in [zone], or
 * `MM-dd HH:mm:ss` when the window crosses midnight there, so two rows from either side of
 * midnight are never read as the same day.
 */
class TimeOfDayText(
    window: TimeWindow,
    private val zone: ZoneId,
) {
    private val formatter: DateTimeFormatter =
        if (window.start.atZone(zone).toLocalDate() == window.end.atZone(zone).toLocalDate()) TIME_ONLY else WITH_DATE

    /** [instant] as a local time in the zone, with the date when the window needs it. */
    fun format(instant: Instant): String = instant.atZone(zone).format(formatter)

    private companion object {
        val TIME_ONLY: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        val WITH_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
    }
}
