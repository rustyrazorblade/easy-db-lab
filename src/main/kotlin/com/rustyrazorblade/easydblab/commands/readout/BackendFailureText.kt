package com.rustyrazorblade.easydblab.commands.readout

import com.rustyrazorblade.easydblab.commands.readout.TerminalText.printable
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.BackendReadException
import java.time.ZoneId

/**
 * What a read-out command (`tracing`, `profiling`) prints when a backend read fails, shared so a
 * Tempo search, a Mimir service list and a Pyroscope read word the same failure the same way: the
 * backend, the read, the window, and the status or the cause. The body and cause text came from
 * the backend, so it is printed through [TerminalText]. A failure that names its request ends with
 * a `Query:` line, and a refused body with a `Reason:` line when the reader gave one.
 */
object BackendFailureText {
    /**
     * The full message for [failure] of the read named [what] ("search", "service list") over
     * [window], with [advice] after a timeout: how to narrow the read.
     */
    fun of(
        failure: BackendReadException,
        window: TimeWindow,
        zone: ZoneId,
        what: String,
        advice: String,
    ): String {
        val described = window.describeIn(zone)
        val lines =
            when (failure) {
                is BackendReadException.TimedOut ->
                    listOf("${failure.backend} did not finish the $what of $described in time.", advice)
                is BackendReadException.BackendError ->
                    listOf("${failure.backend} $what of $described failed with status ${failure.status}: ${printable(failure.firstLine)}")
                is BackendReadException.BadResponse ->
                    listOfNotNull(
                        "${failure.backend} answered the $what of $described with status ${failure.status} " +
                            "and a body that is not a $what result: ${printable(failure.firstLine)}",
                        failure.reason?.let { "Reason: ${printable(it)}" },
                    )
                is BackendReadException.Unreachable ->
                    listOf(
                        "Could not reach ${failure.backend} for the $what of $described: ${printable(
                            failure.cause?.message ?: failure.message.orEmpty(),
                        )}",
                    )
            }
        return (lines + listOfNotNull(failure.query?.let { "Query: $it" })).joinToString("\n")
    }
}
