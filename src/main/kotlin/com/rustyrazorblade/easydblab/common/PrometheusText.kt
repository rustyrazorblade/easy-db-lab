package com.rustyrazorblade.easydblab.common

/**
 * Reads the Prometheus text exposition format, the body a `/metrics` endpoint serves. It is the one
 * reader of that format in the CLI, so every caller splits a sample line the same way: the name, the
 * label set (whose quoted values may hold `}`, spaces and escaped quotes), the value, and an optional
 * trailing timestamp that is ignored.
 */
object PrometheusText {
    /**
     * One sample line.
     *
     * @property name the metric name
     * @property labels the label set as it appears on the wire, braces included (`{tenant="acme"}`),
     *   or `""` for an unlabelled sample
     * @property value the sample's value, or null when the line holds no value that parses
     */
    data class Sample(
        val name: String,
        val labels: String,
        val value: Double?,
    )

    /** Every sample line of [text], in order; comment (`#`) and blank lines are skipped. */
    fun samples(text: String): Sequence<Sample> =
        text
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith('#') }
            .map(::sample)

    /**
     * Each sample of [metric] in [text], by its label set as it appears on the wire. A value that
     * does not parse reads as NaN here, not null, so a caller that prints the map still shows the
     * series. When a label set appears twice, the last line wins.
     */
    fun samples(
        text: String,
        metric: String,
    ): Map<String, Double> =
        samples(text)
            .filter { it.name == metric }
            .associate { it.labels to (it.value ?: Double.NaN) }

    private fun sample(line: String): Sample {
        val nameEnd = line.indexOfFirst { it == '{' || it == ' ' || it == '\t' }.let { if (it < 0) line.length else it }
        val name = line.substring(0, nameEnd)
        val rest = line.substring(nameEnd)
        val labels = if (rest.startsWith('{')) rest.substring(0, labelsEnd(rest) + 1) else ""
        val value =
            rest
                .substring(labels.length)
                .trim()
                .split(' ', '\t')
                .firstOrNull()
                ?.let(::parseValue)
        return Sample(name, labels, value)
    }

    /**
     * A sample value: a float, or Prometheus's `+Inf`, `-Inf` and `NaN`, which Kotlin's parser does
     * not take as written. Prometheus reads these, and `Infinity`, in any case, so this does too.
     */
    private fun parseValue(token: String): Double? =
        when (token.lowercase()) {
            "+inf", "inf", "+infinity", "infinity" -> Double.POSITIVE_INFINITY
            "-inf", "-infinity" -> Double.NEGATIVE_INFINITY
            "nan" -> Double.NaN
            else -> token.toDoubleOrNull()
        }

    /**
     * The index of the `}` that closes the label set opening [labels], skipping quoted values. An
     * unclosed label set runs to the end of the line, so that line has no value.
     */
    private fun labelsEnd(labels: String): Int {
        var quoted = false
        var escaped = false
        labels.forEachIndexed { i, c ->
            when {
                escaped -> escaped = false
                c == '\\' && quoted -> escaped = true
                c == '"' -> quoted = !quoted
                c == '}' && !quoted -> return i
            }
        }
        return labels.length - 1
    }
}
