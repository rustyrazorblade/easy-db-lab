package com.rustyrazorblade.easydblab.common

import java.time.Clock
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** A time, duration or window the user typed that [TimeParser] cannot read. The message says what to type instead. */
class TimeParseException(
    message: String,
) : IllegalArgumentException(message)

/**
 * The one parser of times and durations the command line reads: `--since`, `--start`, `--end` of
 * every read command, and `grafana annotate --time`. It is pure: the clock and the zone are
 * constructor parameters, so a test fixes them.
 *
 * A duration is one or more `<n><unit>` parts, the unit one of `ms`, `s`, `m`, `h`, `d`, `w`
 * (`90m`, `1h30m`). A point in time is one of:
 * - `now`;
 * - `+<duration>` or `-<duration>`, from now;
 * - an ISO-8601 instant or offset date-time (`2026-12-19T17:04:05Z`, `2026-12-19T09:04:05-08:00`);
 * - a local date-time (`2026-12-19T09:04:05`, `2026-12-19 09:04`), read in [zone];
 * - a time of day `HH:mm` or `HH:mm:ss`, today in [zone];
 * - epoch milliseconds, 13 digits or more (September 2001 on).
 *
 * Fewer digits, such as `0930`, fail naming `HH:mm`, so a typo cannot scan from 1970. A local time
 * in a daylight-saving gap fails; one that occurs twice takes the earlier offset.
 */
class TimeParser(
    private val clock: Clock,
    private val zone: ZoneId,
) {
    /** The length [text] names, e.g. `90m` or `1h30m`. */
    fun parseDuration(text: String): Duration {
        val trimmed = text.trim()
        if (!DURATION_WHOLE.matches(trimmed)) {
            throw TimeParseException(
                "Cannot read duration '$text'. Use one or more <number><unit> parts, the unit ms, s, m, h, d or w: 90m, 1h30m, 2d.",
            )
        }
        return try {
            sumOfParts(trimmed)
        } catch (e: ArithmeticException) {
            throw TimeParseException("Duration '$text' is too large.").also { it.initCause(e) }
        }
    }

    /** The total of every `<n><unit>` part of [text]; an amount too large for a `Long` or a `Duration` is an [ArithmeticException]. */
    private fun sumOfParts(text: String): Duration =
        DURATION_PART.findAll(text).fold(Duration.ZERO) { total, part ->
            val amount = part.groupValues[1].toLongOrNull() ?: throw ArithmeticException("amount ${part.groupValues[1]} overflows a Long")
            total.plus(UNITS.getValue(part.groupValues[2]).multipliedBy(amount))
        }

    /** The instant [text] names, in any of the forms described on the class. */
    fun parsePoint(text: String): Instant {
        val trimmed = text.trim()
        return when {
            trimmed.equals(NOW, ignoreCase = true) -> clock.instant()
            trimmed.startsWith("+") -> clock.instant().plus(parseDuration(trimmed.drop(1)))
            trimmed.startsWith("-") -> clock.instant().minus(parseDuration(trimmed.drop(1)))
            trimmed.all { it.isDigit() } && trimmed.isNotEmpty() -> parseEpochMillis(trimmed)
            TIME_OF_DAY.matches(trimmed) -> parseTimeOfDay(trimmed)
            else -> parseDateTime(trimmed)
        }
    }

    /**
     * The window `--since`, `--start` and `--end` select. With none of them it is the last
     * [defaultLength]; `--since D` is `[now - D, now]`; `--start S` is `[S, end or now]`; `--end E`
     * alone is `[E - length, E]`, the length being `--since` or [defaultLength].
     *
     * @throws TimeParseException on `--since` with `--start`, a start that is not before its end,
     *   or an unreadable value.
     */
    fun window(
        since: String? = null,
        start: String? = null,
        end: String? = null,
        defaultLength: Duration = DEFAULT_LENGTH,
    ): TimeWindow {
        if (since != null && start != null) {
            throw TimeParseException("--since cannot be combined with --start: give a length back from the end, or a start, not both.")
        }
        val endInstant = end?.let { parsePoint(it) } ?: clock.instant()
        val startInstant =
            when {
                start != null -> parsePoint(start)
                else -> endInstant.minus(since?.let { parseDuration(it) } ?: defaultLength)
            }
        if (!startInstant.isBefore(endInstant)) {
            throw TimeParseException(
                "The start ${describe(startInstant)} is not before the end ${describe(endInstant)} (times are read in $zone).",
            )
        }
        return TimeWindow(startInstant, endInstant)
    }

    /** [instant] as a date-time with its offset in [zone], for a message or a window line. */
    fun describe(instant: Instant): String = ZonedDateTime.ofInstant(instant, zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    private fun parseEpochMillis(digits: String): Instant {
        if (digits.length < EPOCH_MILLIS_DIGITS) {
            throw TimeParseException(
                "'$digits' is too short for epoch milliseconds (13 digits or more). For a time of day write HH:mm, e.g. 09:30.",
            )
        }
        val millis = digits.toLongOrNull() ?: throw TimeParseException("Epoch milliseconds '$digits' is too large.")
        return Instant.ofEpochMilli(millis)
    }

    private fun parseTimeOfDay(text: String): Instant {
        val time =
            try {
                LocalTime.parse(text, TIME_OF_DAY_FORMAT)
            } catch (e: DateTimeException) {
                throw TimeParseException("Cannot read time of day '$text'. Use HH:mm or HH:mm:ss.").also { it.initCause(e) }
            }
        return resolveLocal(LocalDateTime.of(LocalDate.now(clock.withZone(zone)), time), text)
    }

    private fun parseDateTime(text: String): Instant {
        runCatching { OffsetDateTime.parse(text).toInstant() }.onSuccess { return it }
        val local =
            try {
                LocalDateTime.parse(text.replace(' ', 'T'))
            } catch (e: DateTimeException) {
                throw TimeParseException(
                    "Cannot read time '$text'. Use now, an offset such as -30m or +1h, an ISO-8601 time such as " +
                        "2026-12-19T17:04:05Z or 2026-12-19T09:04:05, a time of day HH:mm, or epoch milliseconds.",
                ).also { it.initCause(e) }
            }
        return resolveLocal(local, text)
    }

    /** [local] in [zone]: refused in a daylight-saving gap, and the earlier offset when it occurs twice. */
    private fun resolveLocal(
        local: LocalDateTime,
        text: String,
    ): Instant {
        if (zone.rules.getValidOffsets(local).isEmpty()) {
            throw TimeParseException(
                "The time '$text' does not exist in $zone: the clocks skip it. Give a different time or an explicit offset.",
            )
        }
        return ZonedDateTime.ofLocal(local, zone, null).toInstant()
    }

    private companion object {
        const val NOW = "now"
        const val EPOCH_MILLIS_DIGITS = 13
        val DEFAULT_LENGTH: Duration = Duration.ofHours(1)
        val DURATION_PART = Regex("""(\d+)(ms|s|m|h|d|w)""")
        val DURATION_WHOLE = Regex("""(?:\d+(?:ms|s|m|h|d|w))+""")
        val TIME_OF_DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm[:ss]")
        val TIME_OF_DAY = Regex("""\d{1,2}:\d{2}(?::\d{2})?""")
        val UNITS =
            mapOf(
                "ms" to Duration.ofMillis(1),
                "s" to Duration.ofSeconds(1),
                "m" to Duration.ofMinutes(1),
                "h" to Duration.ofHours(1),
                "d" to Duration.ofDays(1),
                "w" to Duration.ofDays(7),
            )
    }
}
