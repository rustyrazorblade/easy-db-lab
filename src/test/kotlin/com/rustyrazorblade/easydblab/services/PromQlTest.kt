package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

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
                """last_over_time(calls_total{cluster="lab"}[1m] offset 90000ms)) or """ +
                """increase(calls_total{cluster="lab"}[90000ms])""",
        )
    }

    @Test
    fun `sumBy groups by the labels`() {
        assertThat(PromQl.sumBy(listOf("a", "b"), "x")).isEqualTo("sum by (a, b) (x)")
    }

    @Test
    fun `regexAlternation matches each value literally`() {
        assertThat(PromQl.regexAlternation(listOf("+Inf", "1.4"))).isEqualTo("\"\\\\+Inf|1\\\\.4\"")
    }
}
