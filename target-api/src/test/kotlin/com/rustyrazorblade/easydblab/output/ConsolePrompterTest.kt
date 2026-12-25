package com.rustyrazorblade.easydblab.output

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * A hidden answer comes from the secret reader; a process with no interactive terminal fails with a
 * typed exception that names the prompt, never a raw state error.
 *
 * Strategy: one table over what the reader gives (a value, a blank, nothing).
 */
class ConsolePrompterTest {
    /** Control: throw `error(...)` again when the reader gives nothing; the no-terminal row fails. */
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
            assertThatThrownBy { prompter.prompt("Secret key", "fallback", secret = true) }
                .isInstanceOfSatisfying(NoInteractiveTerminalException::class.java) {
                    assertThat(it.prompt).isEqualTo("Secret key")
                }
        } else {
            assertThat(prompter.prompt("Secret key", "fallback", secret = true)).isEqualTo(expected)
        }
    }
}
