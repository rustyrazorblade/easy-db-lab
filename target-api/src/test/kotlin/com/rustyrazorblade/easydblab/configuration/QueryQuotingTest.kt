package com.rustyrazorblade.easydblab.configuration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.random.Random

class QueryQuotingTest {
    @Test
    fun `a plain value is wrapped in double quotes`() {
        assertThat(quoteLabelValue("db0")).isEqualTo("\"db0\"")
    }

    @Test
    fun `quotes and backslashes are escaped, so the value cannot end the string early`() {
        assertThat(quoteLabelValue("""a"b\c""")).isEqualTo("""a\"b\\c""".let { "\"" + it + "\"" })
    }

    @Test
    fun `a backslash before a quote is escaped once each, not merged`() {
        // The value is  \"  : the backslash becomes two, then the quote gets its own.
        assertThat(quoteLabelValue("\\\"")).isEqualTo("\"" + "\\\\" + "\\\"" + "\"")
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource("controlCharacters")
    fun `a control character is written as its Go escape`(
        value: String,
        expected: String,
    ) {
        assertThat(quoteLabelValue(value)).isEqualTo("\"$expected\"")
    }

    /**
     * For random values over quotes, backslashes, every kind of control character and a few plain
     * and non-ASCII ones, the quoted text holds no raw control character and reads back, with Go's
     * string escapes, as the value.
     */
    @Test
    fun `any value quotes to a string with no raw control character that reads back as the value`() {
        val random = Random(SEED)
        repeat(CASES) {
            val value = String(CharArray(random.nextInt(0, 8)) { ALPHABET[random.nextInt(ALPHABET.length)] })

            val quoted = quoteLabelValue(value)

            assertThat(quoted).startsWith("\"").endsWith("\"")
            assertThat(quoted.toList()).noneMatch { Character.isISOControl(it) }
            assertThat(goUnquote(quoted.substring(1, quoted.length - 1))).isEqualTo(value)
        }
    }

    /** The body of a Go double-quoted string read with the escapes [quoteLabelValue] writes. */
    private fun goUnquote(body: String): String =
        buildString {
            var i = 0
            while (i < body.length) {
                val char = body[i]
                check(char != '"') { "an unescaped quote ends the string early at $i in $body" }
                if (char != '\\') {
                    append(char)
                    i++
                    continue
                }
                when (val escape = body[i + 1]) {
                    '\\', '"' -> append(escape).also { i += 2 }
                    'n' -> append('\n').also { i += 2 }
                    'r' -> append('\r').also { i += 2 }
                    't' -> append('\t').also { i += 2 }
                    'x' -> append(body.substring(i + 2, i + 4).toInt(HEX).toChar()).also { i += 4 }
                    'u' -> append(body.substring(i + 2, i + 6).toInt(HEX).toChar()).also { i += 6 }
                    else -> error("unknown escape \\$escape in $body")
                }
            }
        }

    private companion object {
        const val SEED = 1356L
        const val CASES = 1000
        const val HEX = 16
        const val ALPHABET = "ab\"\\\n\r\t\u0000\u0001\u001b\u001f\u007f\u0080\u009féπ "

        @JvmStatic
        fun controlCharacters(): List<Arguments> =
            listOf(
                Arguments.of("a\nb", "a\\nb"),
                Arguments.of("\r", "\\r"),
                Arguments.of("\t", "\\t"),
                Arguments.of("\u0000", "\\x00"),
                Arguments.of("\u001b[31m", "\\x1b[31m"),
                Arguments.of("\u007f", "\\x7f"),
                Arguments.of("\u0085", "\\u0085"),
            )
    }
}
