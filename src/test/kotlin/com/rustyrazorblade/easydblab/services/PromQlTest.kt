package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import kotlin.random.Random

/** The PromQL builders: label quoting, selector rendering, and the window count query text. */
class PromQlTest {
    @Test
    fun `a quote and a backslash in a label value are escaped`() {
        val selector = PromSelector("up", listOf(PromMatcher.eq("job", "a\"b\\c")))

        assertThat(selector.render()).isEqualTo("""up{job="a\"b\\c"}""")
    }

    @Test
    fun `a selector renders its matchers in order with each operator`() {
        val selector =
            PromSelector(
                "m",
                listOf(PromMatcher.eq("a", "1"), PromMatcher.ne("b", "2"), PromMatcher.re("c", "x.*"), PromMatcher.nre("d", "y")),
            )

        assertThat(selector.render()).isEqualTo("""m{a="1", b!="2", c=~"x.*", d!~"y"}""")
    }

    @Test
    fun `windowCount counts a series born in the window by its last value and the rest by increase`() {
        val selector = PromSelector("calls_total", listOf(PromMatcher.eq("cluster", "lab")))

        val query = PromQl.windowCount(selector, Duration.ofSeconds(90))

        assertThat(query).isEqualTo(
            """(last_over_time(calls_total{cluster="lab"}[90000ms]) unless """ +
                """last_over_time(calls_total{cluster="lab"}[60s] offset 90000ms)) or """ +
                """increase(calls_total{cluster="lab"}[90000ms])""",
        )
    }

    @Test
    fun `sumBy groups by the labels`() {
        assertThat(PromQl.sumBy(listOf("a", "b"), "x")).isEqualTo("sum by (a, b) (x)")
    }

    @Test
    fun `regexAlternation escapes each value as RE2 QuoteMeta does and joins them with a bar`() {
        val regex = PromQl.regexAlternation(listOf("+Inf", "1.4", """a|b\c"""))

        assertThat(regex).isEqualTo("""\+Inf|1\.4|a\|b\\c""")
        assertThat(PromSelector("m").with(PromMatcher.re("le", regex)).render())
            .isEqualTo("""m{le=~"\\+Inf|1\\.4|a\\|b\\\\c"}""")
    }

    /**
     * For random values over an alphabet of every RE2 metacharacter and a few plain ones, the
     * alternation matches each value whole and no other string of that alphabet. Java's regex
     * reads these escapes as RE2 does.
     */
    @Test
    fun `regexAlternation matches exactly its values for any values of metacharacters`() {
        val random = Random(REGEX_SEED)
        repeat(REGEX_CASES) {
            val values = List(random.nextInt(1, 5)) { randomText(random) }.distinct()
            val others = List(REGEX_PROBES) { randomText(random) } + values.map { it + "x" } + values.map { "x$it" }
            val regex = Regex(PromQl.regexAlternation(values))

            assertThat(values).allMatch { regex.matches(it) }
            assertThat(others.filter { it !in values }).noneMatch { regex.matches(it) }
        }
    }

    private fun randomText(random: Random): String = String(CharArray(random.nextInt(1, 6)) { ALPHABET[random.nextInt(ALPHABET.length)] })

    private companion object {
        const val ALPHABET = """\.+*?()|[]{}^${'$'}a1I"""
        const val REGEX_SEED = 1356L
        const val REGEX_CASES = 500
        const val REGEX_PROBES = 20
    }
}
