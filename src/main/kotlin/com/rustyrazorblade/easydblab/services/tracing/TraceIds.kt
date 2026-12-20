package com.rustyrazorblade.easydblab.services.tracing

/**
 * The one form a trace ID takes inside the tool: 32 lowercase hex digits, the form `tracing get`
 * takes and Tempo and the exemplars print. Backends and users write the same ID in other cases and
 * with leading zeros dropped, so every place that reads one normalizes it here.
 */
object TraceIds {
    /** How many hex digits a trace ID has. */
    const val DIGITS = 32

    private val HEX = Regex("[0-9a-fA-F]{1,$DIGITS}")

    /** [raw] lowercased and padded on the left with zeros to [DIGITS] digits, without checking that it is hex. */
    fun normalize(raw: String): String = raw.lowercase().padStart(DIGITS, '0')

    /** [raw] as [normalize] gives it when it is 1 to [DIGITS] hex digits in any case, otherwise null. */
    fun parse(raw: String): String? = raw.takeIf { HEX.matches(it) }?.let(::normalize)
}
