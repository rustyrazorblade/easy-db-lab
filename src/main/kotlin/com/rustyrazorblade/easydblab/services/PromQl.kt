package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.quoteLabelValue
import java.time.Duration

/**
 * One label matcher of a [PromSelector], such as `state="idle"` or `device!~"loop.*"`.
 *
 * The value is quoted through [quoteLabelValue] when the matcher is built, so a quote or a
 * backslash in it cannot end the string early. A regex value is the caller's regex: escape any
 * literal part first (see [PromQl.regexAlternation]).
 */
class PromMatcher private constructor(
    private val label: String,
    private val operator: String,
    private val quotedValue: String,
) {
    /** The matcher as PromQL text. */
    fun render(): String = "$label$operator$quotedValue"

    override fun toString(): String = render()

    companion object {
        /** `label="value"`. */
        fun eq(
            label: String,
            value: String,
        ) = PromMatcher(label, "=", quoteLabelValue(value))

        /** `label!="value"`. */
        fun ne(
            label: String,
            value: String,
        ) = PromMatcher(label, "!=", quoteLabelValue(value))

        /** `label=~"regex"`. */
        fun re(
            label: String,
            regex: String,
        ) = PromMatcher(label, "=~", quoteLabelValue(regex))

        /** `label!~"regex"`. */
        fun nre(
            label: String,
            regex: String,
        ) = PromMatcher(label, "!~", quoteLabelValue(regex))

        /** `label=~"v1|v2|..."` where every value matches literally. */
        fun anyOf(
            label: String,
            values: List<String>,
        ) = PromMatcher(label, "=~", PromQl.regexAlternation(values))
    }
}

/** A metric name with its [matchers]: the raw series selector the [PromQl] builders wrap. */
data class PromSelector(
    val metric: String,
    val matchers: List<PromMatcher> = emptyList(),
) {
    /** The selector as PromQL text, matchers in the order given. */
    fun render(): String = if (matchers.isEmpty()) metric else "$metric{${matchers.joinToString(", ") { it.render() }}}"

    /** This selector with [more] matchers added after the existing ones. */
    fun with(vararg more: PromMatcher): PromSelector = copy(matchers = matchers + more)
}

/**
 * Builders for the PromQL this tool writes, so every query quotes its values and counts a window
 * the same way. It sits beside [MimirQueryService], its port, so `metrics stream` and the tracing
 * commands share it without reaching into each other.
 */
object PromQl {
    private const val RE2_SPECIAL = "\\.+*?()|[]{}^$"
    private const val NEW_SERIES_LOOKBACK = "1m"

    /**
     * How many events a counter gained over the [window] ending at the query time, for the raw
     * selector [selector]: `(last_over_time(S[W]) unless last_over_time(S[1m] offset W)) or
     * increase(S[W])`, W being the window in whole milliseconds.
     *
     * Remote write carries no created timestamp, so `increase` takes a new series' first sample as
     * its baseline. The span-metrics connector writes a new calls series with a 0 first sample, but
     * a new duration-histogram series starts at its first value, so `increase` reads it as one
     * flush short (a one-burst series reads 0). The first arm covers that: a series with a sample
     * in the window but none in the minute before it is new, and counts by its last value. The second arm counts every other
     * series with `increase`, which also reads a collector restart as a counter reset.
     *
     * Known limit (ADV-28): a series with no sample in the minute before the window (a collector
     * restart, or a producer that paused over a minute at the boundary) reads as born, and its last
     * value also counts events from before the window, so the count is too high.
     */
    fun windowCount(
        selector: PromSelector,
        window: Duration,
    ): String {
        val raw = selector.render()
        val range = "${window.toMillis()}ms"
        return "(last_over_time($raw[$range]) unless last_over_time($raw[$NEW_SERIES_LOOKBACK] offset $range)) or increase($raw[$range])"
    }

    /** `sum by (a, b) (expr)`. */
    fun sumBy(
        labels: List<String>,
        expr: String,
    ): String = "sum by (${labels.joinToString(", ")}) ($expr)"

    /**
     * The quoted regex that matches exactly one of [values]. Each value is escaped by RE2's
     * `QuoteMeta` rules (every character of `\.+*?()|[]{}^$`), the results are joined with `|`,
     * and the whole is quoted as a label value, so `+Inf` renders as `"\\+Inf"` and `1.4` as
     * `"1\\.4"`.
     */
    fun regexAlternation(values: List<String>): String = quoteLabelValue(values.joinToString("|") { value -> quoteMeta(value) })

    private fun quoteMeta(value: String): String =
        buildString {
            value.forEach { char ->
                if (char in RE2_SPECIAL) append('\\')
                append(char)
            }
        }
}
