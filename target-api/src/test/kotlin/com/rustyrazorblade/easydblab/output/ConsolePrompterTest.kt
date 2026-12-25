package com.rustyrazorblade.easydblab.output

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * A hidden answer comes from the secret reader; a process with no interactive terminal fails with a
 * typed exception that names the prompt, never a raw state error.
 *
 * Strategy: one table over what the reader gives (a value, a blank, nothing).
 */
class ConsolePrompterTest {
    /**
     * Control: throw `error(...)` again when the reader gives nothing; the no-terminal row fails. Control:
     * throw without ending the prompt line; the no-terminal row fails, because the refusal would then be
     * printed on the prompt's line.
     */
    @ParameterizedTest(name = "reader gives {0}")
    @CsvSource(
        "s3cret, s3cret",
        "'', fallback",
        "NONE, NO_TERMINAL",
        nullValues = ["NONE"],
    )
    fun `a hidden answer is read from the terminal, and no terminal is a typed failure`(
        read: String?,
        expected: String,
    ) {
        val prompter = ConsolePrompter(secretReader = { read?.toCharArray() })

        if (expected == "NO_TERMINAL") {
            val printed = printedBy { prompter.prompt("Secret key", "fallback", secret = true) }

            assertThat(printed.failure)
                .isInstanceOfSatisfying(NoInteractiveTerminalException::class.java) {
                    assertThat(it.prompt).isEqualTo("Secret key")
                }
            assertThat(printed.text).isEqualTo("Secret key [fallback]: " + System.lineSeparator())
        } else {
            assertThat(prompter.prompt("Secret key", "fallback", secret = true)).isEqualTo(expected)
        }
    }

    /** What [block] printed to stdout, and what it threw. */
    private data class Printed(
        val text: String,
        val failure: Throwable?,
    )

    private fun printedBy(block: () -> Unit): Printed {
        val original = System.out
        val captured = ByteArrayOutputStream()
        System.setOut(PrintStream(captured, true, Charsets.UTF_8))
        val failure =
            try {
                runCatching(block).exceptionOrNull()
            } finally {
                System.setOut(original)
            }
        return Printed(captured.toString(Charsets.UTF_8), failure)
    }
}
