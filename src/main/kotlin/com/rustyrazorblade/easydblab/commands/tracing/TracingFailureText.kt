package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.commands.tracing.TerminalText.printable
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.tracing.SearchStepFailed
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplarLookupFailed
import java.time.ZoneId

/**
 * What the `tracing` commands print when a backend read fails, shared so a Tempo search and a Mimir
 * service list word the same failure the same way: the backend, the window, and the status or the cause.
 */
object TracingFailureText {
    /**
     * The full message for [failure] of the read named [what] ("search", "service list") over [window].
     */
    fun of(
        failure: Throwable,
        window: TimeWindow,
        zone: ZoneId,
        what: String = SEARCH,
    ): String {
        val described = window.describeIn(zone)
        val advice =
            if (what == SEARCH) {
                "Try a shorter --since, or a narrower filter (--operation, --host, --attr, --min-duration)."
            } else {
                "Try a shorter --since."
            }
        return when (failure) {
            is TraceSearchException.TimedOut ->
                """
                |${failure.backend} did not finish the $what of $described in time.
                |$advice
                """.trimMargin()
            is TraceSearchException.BackendError ->
                """
                |${failure.backend} $what of $described failed with status ${failure.status}: ${printable(failure.firstLine)}
                |Query: ${failure.query}
                """.trimMargin()
            is TraceSearchException.BadResponse ->
                "${failure.backend} answered the $what of $described with status ${failure.status} " +
                    "and a body that is not a $what result: ${printable(failure.firstLine)}"
            is TraceSearchException.Unreachable ->
                "Could not reach ${failure.backend} for the $what of $described: ${printable(
                    failure.cause?.message ?: failure.message.orEmpty(),
                )}"
            is SpanExemplarLookupFailed -> of(failure.cause, window, zone, EXEMPLAR_LOOKUP)
            is SearchStepFailed ->
                """
                |${failure.header()}
                |${of(failure.cause, window, zone, what)}
                """.trimMargin()
            is IllegalArgumentException -> failure.message ?: failure::class.simpleName.orEmpty()
            else -> "Trace $what of $described failed: ${printable(failure.message ?: failure::class.simpleName.orEmpty())}"
        }
    }

    /** [failure] in a few words, for a line that reports it beside other output: `Mimir 503`, `Mimir timed out`. */
    fun brief(failure: Throwable): String =
        when (failure) {
            is TraceSearchException.BackendError -> "${failure.backend} ${failure.status}: ${printable(failure.firstLine)}"
            is TraceSearchException.BadResponse -> "${failure.backend} ${failure.status}: ${printable(failure.firstLine)}"
            is TraceSearchException.TimedOut -> "${failure.backend} timed out"
            is TraceSearchException.Unreachable -> "${failure.backend} unreachable: ${printable(
                failure.cause?.message ?: failure.message.orEmpty(),
            )}"
            else -> printable(failure.message ?: failure::class.simpleName.orEmpty())
        }

    private fun SearchStepFailed.header(): String {
        val floorText = floor?.let { ">= ${SlowestFooter.floor(it)}" } ?: "no floor"
        val discarded = if (step == 2) "the result of search 1 is" else "the results of searches 1 to ${step - 1} are"
        return "search $step of $steps ($floorText) failed; $discarded discarded."
    }

    /** The [what] of a Tempo trace search. */
    const val SEARCH = "search"

    /** The [what] of `tracing aggregate`'s exemplar lookup, which follows its histogram read. */
    const val EXEMPLAR_LOOKUP = "span exemplar lookup"
}
