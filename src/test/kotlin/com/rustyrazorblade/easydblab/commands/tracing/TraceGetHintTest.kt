package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.common.TimeParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** The `tracing get` command [TraceGetHint] prints for a trace: its ID and a window that rounds outward around it. */
class TraceGetHintTest {
    private companion object {
        val ZONE: ZoneId = ZoneId.of("America/Los_Angeles")

        /** 00:10 on Dec 20 in Los Angeles: the user runs the printed command just after midnight. */
        val AFTER_MIDNIGHT: Clock = Clock.fixed(Instant.parse("2026-12-20T08:10:00Z"), ZoneOffset.UTC)

        /** 23:58:30.25 on Dec 19 in Los Angeles: the trace is from the day before. */
        val TRACE_START: Instant = Instant.parse("2026-12-20T07:58:30.250Z")
        val TRACE_DURATION: Duration = Duration.ofMillis(2_500)
    }

    private fun option(
        command: String,
        name: String,
    ): String {
        val words = command.split(" ")
        return words[words.indexOf(name) + 1]
    }

    @Test
    fun `the printed window reads back to the trace's window plus five minutes, across local midnight`() {
        val command = TraceGetHint.command("0af7651916cd43dd8448eb211c80319c", TRACE_START, TRACE_DURATION)
        val parser = TimeParser(AFTER_MIDNIGHT, ZONE)

        val start = parser.parsePoint(option(command, "--start"))
        val end = parser.parsePoint(option(command, "--end"))

        val expectedStart = TRACE_START.minus(TraceGetHint.MARGIN)
        val expectedEnd = TRACE_START.plus(TRACE_DURATION).plus(TraceGetHint.MARGIN)
        assertThat(start).isBetween(expectedStart.minusSeconds(1), expectedStart)
        assertThat(end).isBetween(expectedEnd, expectedEnd.plusSeconds(1))
    }

    @Test
    fun `the printed window is a valid window that holds the whole trace`() {
        val command = TraceGetHint.command("0af7651916cd43dd8448eb211c80319c", TRACE_START, TRACE_DURATION)

        val window =
            TimeParser(AFTER_MIDNIGHT, ZONE).window(
                since = null,
                start = option(command, "--start"),
                end = option(command, "--end"),
                defaultLength = Duration.ofHours(1),
            )

        assertThat(window.start).isBefore(TRACE_START)
        assertThat(window.end).isAfter(TRACE_START.plus(TRACE_DURATION))
        assertThat(command).startsWith("easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --start ")
    }
}
