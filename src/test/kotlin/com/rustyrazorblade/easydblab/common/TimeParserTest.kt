package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * [TimeParser] over a fixed clock (2026-12-19T18:00:00Z, which is 10:00 in `America/Los_Angeles`,
 * UTC-8), so every point and window has one answer.
 */
class TimeParserTest {
    private val now = Instant.parse("2026-12-19T18:00:00Z")
    private val zone = ZoneId.of("America/Los_Angeles")
    private val parser = TimeParser(Clock.fixed(now, ZoneOffset.UTC), zone)

    private fun at(text: String): Instant = Instant.parse(text)

    @Test
    fun `no option is the last hour ending now`() {
        assertThat(parser.window()).isEqualTo(TimeWindow(at("2026-12-19T17:00:00Z"), now))
    }

    @Test
    fun `a command's own default length replaces the hour`() {
        assertThat(parser.window(defaultLength = Duration.ofDays(1))).isEqualTo(TimeWindow(at("2026-12-18T18:00:00Z"), now))
    }

    @Test
    fun `now is the clock's instant`() {
        assertThat(parser.parsePoint("now")).isEqualTo(now)
    }

    @Test
    fun `signed durations are counted from now`() {
        assertThat(parser.parsePoint("-30m")).isEqualTo(at("2026-12-19T17:30:00Z"))
        assertThat(parser.parsePoint("+2h")).isEqualTo(at("2026-12-19T20:00:00Z"))
    }

    @Test
    fun `a duration is one or more number and unit parts`() {
        assertThat(parser.parseDuration("1h30m")).isEqualTo(Duration.ofMinutes(90))
        assertThat(parser.parseDuration("90m")).isEqualTo(Duration.ofMinutes(90))
        assertThat(parser.parseDuration("1w")).isEqualTo(Duration.ofDays(7))
        assertThat(parser.parseDuration("250ms")).isEqualTo(Duration.ofMillis(250))
        assertThat(parser.parseDuration("1m5s")).isEqualTo(Duration.ofSeconds(65))
    }

    @Test
    fun `an ISO instant and an offset time are read as written`() {
        assertThat(parser.parsePoint("2026-12-19T17:04:05Z")).isEqualTo(at("2026-12-19T17:04:05Z"))
        assertThat(parser.parsePoint("2026-12-19T09:04:05-08:00")).isEqualTo(at("2026-12-19T17:04:05Z"))
    }

    @Test
    fun `a local date-time is read in the zone`() {
        assertThat(parser.parsePoint("2026-12-19T09:04:05")).isEqualTo(at("2026-12-19T17:04:05Z"))
        assertThat(parser.parsePoint("2026-07-01 09:04")).isEqualTo(at("2026-07-01T16:04:00Z"))
    }

    @Test
    fun `a time of day is today in the zone`() {
        assertThat(parser.parsePoint("09:30")).isEqualTo(at("2026-12-19T17:30:00Z"))
        assertThat(parser.parsePoint("9:30:15")).isEqualTo(at("2026-12-19T17:30:15Z"))
    }

    @Test
    fun `thirteen digits or more are epoch milliseconds`() {
        assertThat(parser.parsePoint("1767225600000")).isEqualTo(Instant.ofEpochMilli(1_767_225_600_000L))
    }

    @Test
    fun `non-ASCII digits are not epoch milliseconds`() {
        // 1767225600000 in Arabic-indic digits: isDigit() is true for them and Long parsing reads them, so only the ASCII check refuses.
        val arabicIndic = "1767225600000".map { '\u0660' + (it - '0') }.joinToString("")

        assertThatThrownBy { parser.parsePoint(arabicIndic) }.isInstanceOf(TimeParseException::class.java)
    }

    @Test
    fun `fewer digits are refused and name the time of day form`() {
        assertThatThrownBy { parser.parsePoint("0930") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("HH:mm")
    }

    @Test
    fun `a local time in a daylight-saving gap is refused`() {
        assertThatThrownBy { parser.parsePoint("2026-03-08T02:30:00") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("America/Los_Angeles")
    }

    @Test
    fun `a local time that occurs twice takes the earlier offset`() {
        // 01:30 on 2026-11-01 is 01:30 PDT (UTC-7) and again 01:30 PST (UTC-8); the earlier is PDT.
        assertThat(parser.parsePoint("2026-11-01T01:30:00")).isEqualTo(at("2026-11-01T08:30:00Z"))
    }

    @Test
    fun `since looks back from now`() {
        assertThat(parser.window(since = "30m")).isEqualTo(TimeWindow(at("2026-12-19T17:30:00Z"), now))
    }

    @Test
    fun `start alone runs to now`() {
        assertThat(parser.window(start = "-2h")).isEqualTo(TimeWindow(at("2026-12-19T16:00:00Z"), now))
    }

    @Test
    fun `end alone is the default length before it`() {
        assertThat(
            parser.window(end = "2026-12-19T12:00:00Z"),
        ).isEqualTo(TimeWindow(at("2026-12-19T11:00:00Z"), at("2026-12-19T12:00:00Z")))
    }

    @Test
    fun `end with since is that length before the end`() {
        assertThat(parser.window(since = "2h", end = "2026-12-19T12:00:00Z"))
            .isEqualTo(TimeWindow(at("2026-12-19T10:00:00Z"), at("2026-12-19T12:00:00Z")))
    }

    @Test
    fun `start with end is exactly that window`() {
        assertThat(
            parser.window(start = "-30m", end = "-10m"),
        ).isEqualTo(TimeWindow(at("2026-12-19T17:30:00Z"), at("2026-12-19T17:50:00Z")))
    }

    @Test
    fun `since with start is refused`() {
        assertThatThrownBy { parser.window(since = "1h", start = "-2h") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("--since")
    }

    @Test
    fun `a start that is not before the end is refused, naming both times and the zone`() {
        assertThatThrownBy { parser.window(start = "2026-12-19T19:00:00Z") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("2026-12-19T11:00:00-08:00")
            .hasMessageContaining("2026-12-19T10:00:00-08:00")
            .hasMessageContaining("America/Los_Angeles")
    }

    @Test
    fun `a time of day later than now is refused as a start`() {
        assertThatThrownBy { parser.window(start = "23:00") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("not before the end")
    }

    @Test
    fun `an unknown duration unit is refused`() {
        assertThatThrownBy { parser.parseDuration("5x") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("5x")
        assertThatThrownBy { parser.window(since = "90") }.isInstanceOf(TimeParseException::class.java)
    }

    @Test
    fun `text that is no point in time is refused`() {
        assertThatThrownBy { parser.parsePoint("yesterday") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("yesterday")
    }

    @Test
    fun `an offset time written with a space is read as written`() {
        assertThat(parser.parsePoint("2026-12-19 09:04Z")).isEqualTo(at("2026-12-19T09:04:00Z"))
        assertThat(parser.parsePoint("2026-12-19 09:04:05-08:00")).isEqualTo(at("2026-12-19T17:04:05Z"))
    }

    @Test
    fun `a duration too large for a Long or a Duration is refused as too large`() {
        listOf("99999999999999999999h", "106751991167301d").forEach { text ->
            assertThatThrownBy { parser.parseDuration(text) }
                .isInstanceOf(TimeParseException::class.java)
                .hasMessage("Duration '$text' is too large.")
        }
    }

    @Test
    fun `epoch milliseconds too large for a Long are refused`() {
        assertThatThrownBy { parser.parsePoint("99999999999999999999") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessage("Epoch milliseconds '99999999999999999999' is too large.")
    }

    @Test
    fun `a time of day out of range is refused naming the form`() {
        listOf("25:00", "9:75").forEach { text ->
            assertThatThrownBy { parser.parsePoint(text) }
                .isInstanceOf(TimeParseException::class.java)
                .hasMessage("Cannot read time of day '$text'. Use HH:mm or HH:mm:ss.")
        }
    }

    @Test
    fun `an offset beyond what an instant holds is refused, not thrown as a date-time error`() {
        assertThatThrownBy { parser.parsePoint("-99999999999w") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("'-99999999999w' reaches outside the times a backend can read")
        assertThatThrownBy { parser.window(since = "99999999999w") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("'--since 99999999999w' reaches outside")
    }

    @Test
    fun `a time whose nanoseconds do not fit in a Long is refused`() {
        // 16000 weeks ahead of 2026 is after 2262; 20000 weeks (about 383 years) back is before 1677.
        assertThatThrownBy { parser.parsePoint("+16000w") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("'+16000w' reaches outside")
        assertThatThrownBy { parser.window(since = "20000w") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("'--since 20000w' reaches outside")
        assertThatThrownBy { parser.parsePoint("9999999999999999") }
            .isInstanceOf(TimeParseException::class.java)
            .hasMessageContaining("reaches outside")
    }
}
