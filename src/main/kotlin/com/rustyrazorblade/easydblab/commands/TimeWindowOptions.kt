package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.common.TimeParseException
import com.rustyrazorblade.easydblab.common.TimeParser
import com.rustyrazorblade.easydblab.common.TimeWindow
import picocli.CommandLine
import picocli.CommandLine.Option
import picocli.CommandLine.ParameterException
import picocli.CommandLine.Spec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * The `--since`, `--start` and `--end` options every read command shares, as a picocli `@Mixin`.
 *
 * A mixin is not a Koin component, so it holds the typed strings only. The owning command calls
 * [resolve] in `execute()` with the `Clock` and `ZoneId` it injects, and a value [TimeParser]
 * cannot read becomes a [ParameterException], which the command line prints as a usage error.
 *
 * @param defaultLength how far back the window reaches when no option is given; the owning command
 *   sets it (one hour for `logs query`, one day for `spark logs`).
 */
class TimeWindowOptions(
    private val defaultLength: Duration = Duration.ofHours(1),
) {
    @Spec(Spec.Target.MIXEE)
    private var spec: CommandLine.Model.CommandSpec? = null

    @Option(
        names = ["--since"],
        description = ["How far back to look, from now or from --end: 30m, 1h30m, 2d (a unit is ms, s, m, h, d or w)"],
    )
    var since: String? = null

    @Option(
        names = ["--start"],
        description = [
            "Start of the window: now, an offset (-1h), an ISO-8601 time (2026-12-19T17:04:05Z), " +
                "a local time (2026-12-19T09:04 or 09:04), or epoch milliseconds",
        ],
    )
    var start: String? = null

    @Option(
        names = ["--end"],
        description = ["End of the window, in the forms --start takes (default: now)"],
    )
    var end: String? = null

    /** The window these options select, with times read against [clock] and [zone]. */
    fun resolve(
        clock: Clock,
        zone: ZoneId,
    ): TimeWindow =
        try {
            TimeParser(clock, zone).window(since, start, end, defaultLength)
        } catch (e: TimeParseException) {
            throw ParameterException(spec?.commandLine() ?: CommandLine(this), e.message ?: "Invalid time window.", e)
        }
}

/** This window as `<start> to <end>`, each with its offset in [zone], for the line a command prints before its results. */
fun TimeWindow.describeIn(zone: ZoneId): String = "${start.describeIn(zone)} to ${end.describeIn(zone)}"

/** This instant as an ISO-8601 date-time with its offset in [zone], the form a command names a window's end in. */
fun Instant.describeIn(zone: ZoneId): String = ZonedDateTime.ofInstant(this, zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
