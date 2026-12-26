package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.commands.readout.BackendFailureText
import com.rustyrazorblade.easydblab.commands.readout.TerminalText.printable
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.tracing.SearchStepFailed
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplarLookupFailed
import java.time.ZoneId

/**
 * What the `tracing` commands print when a read fails. A backend's own failure is worded by
 * [BackendFailureText], with tracing's advice after a timeout; this adds the failures only tracing
 * has: a failed exemplar lookup, a failed step of `--sort duration`, and a refused request.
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
    ): String =
        when (failure) {
            is BackendReadException -> BackendFailureText.of(failure, window, zone, what, advice(what))
            is SpanExemplarLookupFailed -> of(failure.cause, window, zone, EXEMPLAR_LOOKUP)
            is SearchStepFailed ->
                """
                |${failure.header()}
                |${of(failure.cause, window, zone, what)}
                """.trimMargin()
            is IllegalArgumentException -> failure.message ?: failure::class.simpleName.orEmpty()
            else ->
                "Trace $what of ${window.describeIn(zone)} failed: " +
                    printable(failure.message ?: failure::class.simpleName.orEmpty())
        }

    /** How to narrow the read named [what] after it timed out: a search has filters to narrow too. */
    private fun advice(what: String): String =
        when (what) {
            SEARCH -> "Try a shorter --since, or a narrower filter (--operation, --host, --attr, --min-duration)."
            else -> "Try a shorter --since."
        }

    /** [failure] in a few words, for a line that reports it beside other output: `Mimir 503`, `Mimir timed out`. */
    fun brief(failure: Throwable): String =
        when (failure) {
            is BackendReadException.BackendError -> "${failure.backend} ${failure.status}: ${printable(failure.firstLine)}"
            is BackendReadException.BadResponse -> "${failure.backend} ${failure.status}: ${printable(failure.firstLine)}"
            is BackendReadException.TimedOut -> "${failure.backend} timed out"
            is BackendReadException.Unreachable -> "${failure.backend} unreachable: ${printable(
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
