package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.quoteLabelValue
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import java.time.Duration

/**
 * Builds the TraceQL that Tempo runs for a [TraceCriteria.Filter].
 *
 * Every spanset is scoped to the filter's cluster, because clusters in one tenant share Tempo's
 * store. Every string and every attribute key is quoted through [quoteLabelValue]; keys always
 * use the quoted `."<key>"` form, so a key such as `foo-bar` is not read as a subtraction. The
 * query selects `resource.host.name`, so each returned span names its host.
 */
object TraceQl {
    private const val SELECT_HOST = "| select(resource.host.name)"
    private const val MOST_RECENT = "with(most_recent=true)"
    private val INTEGER = Regex("-?(0|[1-9]\\d*)")
    private val DECIMAL = Regex("-?(0|[1-9]\\d*)\\.\\d+")
    private val BOOLEANS = setOf("true", "false")

    /** TraceQL's duration units, largest first, with their length in nanoseconds. */
    private val UNITS =
        listOf(
            "h" to Duration.ofHours(1).toNanos(),
            "m" to Duration.ofMinutes(1).toNanos(),
            "s" to Duration.ofSeconds(1).toNanos(),
            "ms" to Duration.ofMillis(1).toNanos(),
            "us" to Constants.Time.NANOS_PER_MICRO,
        )

    /**
     * The query for [filter]: one spanset of its clauses, a second spanset holding an error span
     * when [TraceCriteria.Filter.errorsOnly], the host selection, and Tempo's newest-first hint
     * when [order] is [TraceOrder.RECENT].
     */
    fun render(
        filter: TraceCriteria.Filter,
        order: TraceOrder,
    ): String {
        val cluster = "resource.cluster = ${quoteLabelValue(filter.cluster)}"
        val clauses =
            buildList {
                add(cluster)
                add("resource.service.name = ${quoteLabelValue(filter.service)}")
                filter.operation?.let { add("name = ${quoteLabelValue(it)}") }
                filter.host?.let { add("resource.host.name = ${quoteLabelValue(it)}") }
                filter.attributes.forEach { (key, value) -> add(".${quoteLabelValue(key)} = ${attributeValue(value)}") }
                filter.minDuration?.let { add("traceDuration >= ${duration(it)}") }
                filter.maxDuration?.let { add("traceDuration <= ${duration(it)}") }
            }
        val spansets =
            buildList {
                add(spanset(clauses))
                if (filter.errorsOnly) add(spanset(listOf(cluster, "status = error")))
            }
        val hint =
            when (order) {
                TraceOrder.RECENT -> " $MOST_RECENT"
                TraceOrder.ANY -> ""
            }
        return spansets.joinToString(" && ") + " $SELECT_HOST" + hint
    }

    private fun spanset(clauses: List<String>): String = clauses.joinToString(" && ", prefix = "{ ", postfix = " }")

    /**
     * [value] as TraceQL compares it: an integer that fits in an int64, a decimal or `true`/`false`
     * unquoted, so it matches an attribute stored as that type, and anything else as a string. A
     * leading zero (`007`) marks an identifier, not a number, so it stays a string.
     */
    private fun attributeValue(value: String): String =
        when {
            (INTEGER.matches(value) && value.toLongOrNull() != null) || DECIMAL.matches(value) || value in BOOLEANS -> value
            else -> quoteLabelValue(value)
        }

    /** [duration] in the largest TraceQL unit that holds it exactly, falling back to nanoseconds. */
    private fun duration(duration: Duration): String {
        val nanos = duration.toNanos()
        return UNITS
            .firstOrNull { (_, length) -> nanos % length == 0L }
            ?.let { (unit, length) -> "${nanos / length}$unit" }
            ?: "${nanos}ns"
    }
}
