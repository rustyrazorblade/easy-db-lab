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
 * the backend, so it is printed through [TerminalText].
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
        return when (failure) {
            is BackendReadException.TimedOut ->
                """
                |${failure.backend} did not finish the $what of $described in time.
                |$advice
                """.trimMargin()
            is BackendReadException.BackendError ->
                """
                |${failure.backend} $what of $described failed with status ${failure.status}: ${printable(failure.firstLine)}
                |Query: ${failure.query}
                """.trimMargin()
            is BackendReadException.BadResponse ->
                "${failure.backend} answered the $what of $described with status ${failure.status} " +
                    "and a body that is not a $what result: ${printable(failure.firstLine)}"
            is BackendReadException.Unreachable ->
                "Could not reach ${failure.backend} for the $what of $described: ${printable(
                    failure.cause?.message ?: failure.message.orEmpty(),
                )}"
        }
    }
}
