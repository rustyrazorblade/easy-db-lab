package com.rustyrazorblade.easydblab.common

import com.rustyrazorblade.easydblab.common.PrometheusText.Sample
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * [PrometheusText] splits each sample line into its name, its label set as written, and its value,
 * whatever a quoted label value holds and whether a timestamp follows the value.
 */
class PrometheusTextTest {
    private fun one(line: String): Sample = PrometheusText.samples(line).single()

    @Test
    fun `a quoted label value may hold a brace, an escaped quote, a backslash and a space`() {
        val labels = """{path="/a}b",msg="say \"hi\"",dir="C:\\",who="a b"}"""

        assertThat(one("x$labels 4")).isEqualTo(Sample("x", labels, 4.0))
    }

    @Test
    fun `a trailing timestamp is not the value`() {
        assertThat(one("""x{a="b"} 3 1700000000000""")).isEqualTo(Sample("x", """{a="b"}""", 3.0))
        assertThat(one("x 3 1700000000000")).isEqualTo(Sample("x", "", 3.0))
    }

    @Test
    fun `tabs separate a sample like spaces`() {
        assertThat(one("x\t5\t1700000000000")).isEqualTo(Sample("x", "", 5.0))
        assertThat(one("x{a=\"b\"}\t5")).isEqualTo(Sample("x", "{a=\"b\"}", 5.0))
    }

    @Test
    fun `an empty label set and a name with colons are read as written`() {
        assertThat(one("x{} 1")).isEqualTo(Sample("x", "{}", 1.0))
        assertThat(one("job:rate5m:sum 2")).isEqualTo(Sample("job:rate5m:sum", "", 2.0))
    }

    @Test
    fun `comment and blank lines are skipped`() {
        val text = "# HELP x a counter\n# TYPE x counter\n\nx 1\n"

        assertThat(PrometheusText.samples(text).toList()).containsExactly(Sample("x", "", 1.0))
    }

    @Test
    fun `Prometheus's special values and exponents parse`() {
        assertThat(one("x +Inf").value).isEqualTo(Double.POSITIVE_INFINITY)
        assertThat(one("x -Inf").value).isEqualTo(Double.NEGATIVE_INFINITY)
        assertThat(one("x Inf").value).isEqualTo(Double.POSITIVE_INFINITY)
        assertThat(one("x +inf").value).isEqualTo(Double.POSITIVE_INFINITY)
        assertThat(one("x -inf").value).isEqualTo(Double.NEGATIVE_INFINITY)
        assertThat(one("x +INFINITY").value).isEqualTo(Double.POSITIVE_INFINITY)
        assertThat(one("x nan").value).isNaN()
        assertThat(one("x -infinity").value).isEqualTo(Double.NEGATIVE_INFINITY)
        assertThat(one("x NaN").value).isNaN()
        assertThat(one("x 1e3").value).isEqualTo(1000.0)
    }

    @Test
    fun `an unclosed label set runs to the end of the line and leaves no value`() {
        val sample = one("x{a=\"b\" 7")

        assertThat(sample.name).isEqualTo("x")
        assertThat(sample.labels).isEqualTo("{a=\"b\" 7")
        assertThat(sample.value).isNull()
    }

    @Test
    fun `a missing or unparsable value is null in a sample and NaN in the map`() {
        assertThat(one("x").value).isNull()
        assertThat(one("x{a=\"b\"} oops").value).isNull()
        assertThat(PrometheusText.samples("x{a=\"b\"} oops", "x").getValue("{a=\"b\"}")).isNaN()
    }

    @Test
    fun `a metric is matched by its whole name, not a prefix`() {
        val text = "x_total 1\nx_total_created 99\nx_total{a=\"b\"} 2"

        assertThat(PrometheusText.samples(text, "x_total")).containsExactlyInAnyOrderEntriesOf(mapOf("" to 1.0, "{a=\"b\"}" to 2.0))
    }

    @Test
    fun `a repeated line is kept twice in the samples and once, the last, in the map`() {
        val text = "x{a=\"b\"} 1\nx{a=\"b\"} 2"

        assertThat(PrometheusText.samples(text).map { it.value }.toList()).containsExactly(1.0, 2.0)
        assertThat(PrometheusText.samples(text, "x")).containsExactlyEntriesOf(mapOf("{a=\"b\"}" to 2.0))
    }
}
