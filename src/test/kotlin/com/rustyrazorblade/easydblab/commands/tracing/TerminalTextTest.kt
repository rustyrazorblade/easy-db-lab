package com.rustyrazorblade.easydblab.commands.tracing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** The terminal-safe form of a string from a trace: every control character escaped, all else kept. */
class TerminalTextTest {
    /** Each row is a control character, ESC to the last C1 code, by its code point. */
    @ParameterizedTest
    @CsvSource(
        "27, \\u001b",
        "7, \\u0007",
        "9, \\u0009",
        "10, \\u000a",
        "13, \\u000d",
        "0, \\u0000",
        "127, \\u007f",
        "155, \\u009b",
        "159, \\u009f",
    )
    fun `a control character becomes its visible escape`(
        code: Int,
        escape: String,
    ) {
        assertThat(TerminalText.printable("a${code.toChar()}b")).isEqualTo("a${escape}b")
    }

    @Test
    fun `every code point below 0x2000 that is not a control character is kept, and none that is survives`() {
        val all = (0 until 0x2000).map { it.toChar() }.joinToString("")

        val printed = TerminalText.printable(all)

        assertThat(printed.filter(Char::isISOControl)).isEmpty()
        assertThat(printed).isEqualTo(
            all.map { if (it.isISOControl()) "\\u%04x".format(it.code) else it.toString() }.joinToString(""),
        )
    }

    @Test
    fun `text with no control character is returned as is`() {
        assertThat(TerminalText.printable("cass read µs × db0+2…")).isEqualTo("cass read µs × db0+2…")
    }
}
