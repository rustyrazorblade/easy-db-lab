package com.rustyrazorblade.easydblab.commands.converters

import com.rustyrazorblade.easydblab.common.TimeParser
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import picocli.CommandLine.TypeConversionException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Tests for [PicoEpochMillisConverter], which parses operator `--time` input to epoch milliseconds.
 *
 * The converter has real parsing branches (now, relative offset, ISO instant, raw millis, and an
 * error path), so each branch is exercised for the value it produces or the failure it raises.
 */
class PicoEpochMillisConverterTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-19T18:00:00Z"), ZoneOffset.UTC)
    private val converter = PicoEpochMillisConverter(TimeParser(clock, ZoneId.of("America/Los_Angeles")))

    @Test
    fun `empty string resolves to now`() {
        assertThat(converter.convert("")).isEqualTo(clock.millis())
    }

    @Test
    fun `now keyword resolves to now`() {
        assertThat(converter.convert("now")).isEqualTo(clock.millis())
    }

    @Test
    fun `raw epoch milliseconds pass through unchanged`() {
        assertThat(converter.convert("1767225600000")).isEqualTo(1767225600000L)
    }

    @Test
    fun `ISO-8601 instant converts to its epoch milliseconds`() {
        val expected = Instant.parse("2026-01-01T12:00:00Z").toEpochMilli()
        assertThat(converter.convert("2026-01-01T12:00:00Z")).isEqualTo(expected)
    }

    @Test
    fun `negative hour offset resolves before now`() {
        assertThat(converter.convert("-2h")).isEqualTo(clock.millis() - 2 * 3_600_000L)
    }

    @Test
    fun `compound offsets such as 1h30m work, as in every time option`() {
        assertThat(converter.convert("-1h30m")).isEqualTo(clock.millis() - 90 * 60_000L)
    }

    @Test
    fun `positive minute offset resolves after now`() {
        assertThat(converter.convert("+30m")).isEqualTo(clock.millis() + 30 * 60_000L)
    }

    @Test
    fun `unparseable value raises a conversion exception`() {
        assertThatThrownBy { converter.convert("yesterday") }
            .isInstanceOf(TypeConversionException::class.java)
            .hasMessageContaining("yesterday")
    }
}
