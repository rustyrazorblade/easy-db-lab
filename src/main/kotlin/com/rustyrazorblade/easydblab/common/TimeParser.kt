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
 * in a daylight-saving gap fails; one that occurs twice takes the earlier offset. A time whose
 * nanoseconds since the epoch do not fit in a `Long` (before 1677 or after 2262) fails, because the
 * backends read that unit.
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
        val instant =
            when {
                trimmed.equals(NOW, ignoreCase = true) -> clock.instant()
                trimmed.startsWith("+") -> shift(text) { clock.instant().plus(parseDuration(trimmed.drop(1))) }
                trimmed.startsWith("-") -> shift(text) { clock.instant().minus(parseDuration(trimmed.drop(1))) }
                trimmed.isNotEmpty() && trimmed.all { it in '0'..'9' } -> parseEpochMillis(trimmed)
                TIME_OF_DAY.matches(trimmed) -> parseTimeOfDay(trimmed)
                else -> parseDateTime(trimmed)
            }
        return inRange(instant, text)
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
                else -> {
                    val length = since?.let { parseDuration(it) } ?: defaultLength
                    val named = "--since ${since ?: length}"
                    inRange(shift(named) { endInstant.minus(length) }, named)
                }
            }
        if (!startInstant.isBefore(endInstant)) {
            throw TimeParseException(
                "The start ${startInstant.describeIn(
                    zone,
                )} is not before the end ${endInstant.describeIn(zone)} (times are read in $zone).",
            )
        }
        return TimeWindow(startInstant, endInstant)
    }

    /** The instant [move] computes; one beyond what an [Instant] holds is a [TimeParseException] naming [text]. */
    private fun shift(
        text: String,
        move: () -> Instant,
    ): Instant =
        try {
            move()
        } catch (e: DateTimeException) {
            throw outOfRange(text).also { it.initCause(e) }
        } catch (e: ArithmeticException) {
            throw outOfRange(text).also { it.initCause(e) }
        }

    /** [instant], refused when a backend cannot take it: nanoseconds since the epoch must fit in a `Long`. */
    private fun inRange(
        instant: Instant,
        text: String,
    ): Instant =
        when {
            instant.isBefore(EARLIEST) || instant.isAfter(LATEST) -> throw outOfRange(text)
            else -> instant
        }

    private fun outOfRange(text: String): TimeParseException =
        TimeParseException("'$text' reaches outside the times a backend can read: give a time between $EARLIEST and $LATEST.")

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
        val iso = text.replace(' ', 'T')
        runCatching { OffsetDateTime.parse(iso).toInstant() }.onSuccess { return it }
        val local =
            try {
                LocalDateTime.parse(iso)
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

        /** The first and last instants whose nanoseconds since the epoch fit in a `Long`, the unit Loki reads. */
        val EARLIEST: Instant = Instant.EPOCH.plusNanos(Long.MIN_VALUE)
        val LATEST: Instant = Instant.EPOCH.plusNanos(Long.MAX_VALUE)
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
