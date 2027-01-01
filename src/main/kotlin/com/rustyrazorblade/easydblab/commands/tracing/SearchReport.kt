package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.commands.readout.TerminalText
import com.rustyrazorblade.easydblab.commands.readout.TextTable
import com.rustyrazorblade.easydblab.commands.readout.TimeOfDayText
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.TraceSummary
import java.time.Duration
import java.time.ZoneId

/**
 * The text `tracing search` prints: one row per trace (ID, start, root, duration, spans, an error
 * mark, hosts), a footer that says which traces these are, and the ready `tracing get` command for
 * the first row. An empty result is one line that names the window, so the user can tell an empty
 * window from a failed search, and says so when the window has not started yet and Tempo was not asked.
 *
 * @property window the window the search read.
 * @property zone the zone times print in.
 * @property limit the most traces the search asked for; a full page says more may match.
 * @property newest whether the search asked for the newest matches, so a full page can say it holds them.
 * @property notStarted whether the window starts in the current second or later, so no search ran.
 * @property slowestFooter the footer of a `--sort duration` search, which says how its rows were
 *   found, in place of the page footer; with no rows it follows the empty line.
 */
class SearchReport(
    private val window: TimeWindow,
    private val zone: ZoneId,
    private val limit: Int,
    private val newest: Boolean,
    private val notStarted: Boolean = false,
    private val slowestFooter: String? = null,
) {
    /** The report of [result], as one string. */
    fun render(result: TraceSearchResult): String {
        val first = result.traces.firstOrNull() ?: return listOfNotNull(empty(), slowestFooter).joinToString("\n")
        val times = TimeOfDayText(window, zone, result.traces.map { it.start })
        return listOf(
            TABLE.render(result.traces.map { row(it, times) }),
            "",
            slowestFooter ?: footer(result.traces.size),
            "Open the first: ${TerminalText.printable(TraceGetHint.command(first.traceId, first.start, first.duration))}",
        ).joinToString("\n")
    }

    private fun empty(): String =
        if (notStarted) {
            "The window ${between()} has not started yet, so Tempo was not asked: no trace can be in it."
        } else {
            "No traces matched ${between()}."
        }

    /** A full page holds the newest matches only; a short one holds every match. */
    private fun footer(count: Int): String =
        when {
            count >= limit && newest -> "The $count newest matching traces ${between()}; raise --limit for more."
            count >= limit -> "$count of the matching traces ${between()}; raise --limit for more."
            count == 1 -> "The only matching trace ${between()}."
            else -> "All $count matching traces ${between()}."
        }

    private fun between(): String = "between ${window.start.describeIn(zone)} and ${window.end.describeIn(zone)}"

    private fun row(
        trace: TraceSummary,
        times: TimeOfDayText,
    ): List<String> =
        listOf(
            TerminalText.printable(trace.traceId),
            times.format(trace.start),
            root(trace),
            duration(trace),
            trace.spanCount?.toString() ?: UNKNOWN,
            if ((trace.errorSpanCount ?: 0) > 0) ERROR_MARK else "",
            hosts(trace),
        )

    private fun root(trace: TraceSummary): String =
        listOfNotNull(trace.rootService, trace.rootOperation)
            .joinToString(" ")
            .ifEmpty { NO_ROOT }
            .let(TerminalText::printable)

    /**
     * `<1ms` below a millisecond: Tempo reports a trace's duration in whole milliseconds and leaves
     * it out under 1 ms, so a shorter trace arrives as zero and a finer unit would print `0µs`.
     */
    private fun duration(trace: TraceSummary): String =
        if (trace.duration < ONE_MILLI) UNDER_A_MILLI else DurationText.format(trace.duration)

    /** `db0`, `db0+2`, or `db0+2…` when the backend matched more spans than it returned. */
    private fun hosts(trace: TraceSummary): String {
        val first = trace.hosts.firstOrNull() ?: return UNKNOWN
        val others = trace.hosts.size - 1
        return TerminalText.printable(first) + (if (others > 0) "+$others" else "") + (if (trace.moreHosts) MORE_MARK else "")
    }

    private companion object {
        const val ERROR_MARK = "!"
        const val MORE_MARK = "…"
        const val UNKNOWN = "-"
        const val NO_ROOT = "<root not received>"
        const val UNDER_A_MILLI = "<1ms"
        val ONE_MILLI: Duration = Duration.ofMillis(1)

        val TABLE =
            TextTable(
                listOf(
                    TextTable.Column("TRACE ID"),
                    TextTable.Column("START"),
                    TextTable.Column("ROOT"),
                    TextTable.Column("DURATION", TextTable.Alignment.RIGHT),
                    TextTable.Column("SPANS", TextTable.Alignment.RIGHT),
                    TextTable.Column("ERR"),
                    TextTable.Column("HOSTS"),
                ),
            )
    }
}
