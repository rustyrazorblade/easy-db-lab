package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.commands.readout.TerminalText
import com.rustyrazorblade.easydblab.commands.readout.TextTable
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.tracing.ServiceSpans
import java.time.ZoneId

/**
 * The text `tracing services` prints: each service with its span count, then its busiest
 * operations indented below it and `+N more` for the rest, and a footer that says the counts are
 * spans sent, not requests. No service prints [NoSpansText].
 *
 * @property window the window the counts cover.
 * @property zone the zone times print in.
 * @property limit the most services the command listed; a longer list says how many were left out.
 */
class ServicesReport(
    private val window: TimeWindow,
    private val zone: ZoneId,
    private val limit: Int,
) {
    /** The report of [services], busiest first, as one string. */
    fun render(services: List<ServiceSpans>): String {
        if (services.isEmpty()) return "${NoSpansText.TEXT}\nWindow: ${between()}."
        val shown = services.take(limit)
        val rows = shown.flatMap(::rows)
        val omitted = services.size - shown.size
        return listOf(
            TABLE.render(rows),
            "",
            footer(shown.size, omitted),
        ).joinToString("\n")
    }

    private fun rows(service: ServiceSpans): List<List<String>> {
        val top = service.operations.take(Constants.Tracing.TOP_OPERATIONS)
        val more = service.operations.size - top.size
        return listOf(listOf(TerminalText.printable(service.service), service.spanCount.toString())) +
            top.map { listOf("  ${TerminalText.printable(it.operation)}", it.spanCount.toString()) } +
            listOfNotNull(if (more > 0) listOf("  +$more more", "") else null)
    }

    private fun footer(
        shown: Int,
        omitted: Int,
    ): String {
        val list = if (omitted > 0) "$shown services listed, $omitted more; raise --limit for them." else "All $shown services listed."
        return "$list\nSpans sent ${between()}. ${Constants.Tracing.SPAN_COUNT_NOTE}"
    }

    private fun between(): String = "between ${window.start.describeIn(zone)} and ${window.end.describeIn(zone)}"

    private companion object {
        val TABLE =
            TextTable(
                listOf(
                    TextTable.Column("SERVICE / OPERATION"),
                    TextTable.Column("SPANS", TextTable.Alignment.RIGHT),
                ),
            )
    }
}

/**
 * The lines `tracing search` prints under an empty result: the services that sent spans in the
 * hint window, each with its span count, or [NoSpansText] when none did.
 *
 * @property window the window the services were read over.
 * @property zone the zone times print in.
 */
class ServicesHint(
    private val window: TimeWindow,
    private val zone: ZoneId,
) {
    /** The hint for [services], as one string. */
    fun render(services: List<ServiceSpans>): String =
        if (services.isEmpty()) {
            NoSpansText.TEXT
        } else {
            val between = "between ${window.start.describeIn(zone)} and ${window.end.describeIn(zone)}"
            (
                listOf("Services that sent spans $between (check the --service name):") +
                    services.map { "  ${TerminalText.printable(it.service)}  ${it.spanCount} spans" }
            ).joinToString("\n")
        }
}
