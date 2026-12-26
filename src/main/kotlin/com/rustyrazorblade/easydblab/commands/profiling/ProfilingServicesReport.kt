package com.rustyrazorblade.easydblab.commands.profiling

import com.rustyrazorblade.easydblab.commands.readout.TerminalText
import com.rustyrazorblade.easydblab.commands.readout.TextTable
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import java.time.ZoneId

/**
 * The text `profiling services` prints: a header line with the window, the `--host` filter and the
 * row count, then one row per service with its hosts, profilers and short types. Every row prints,
 * because it is a discovery list. `HOSTS` shows the first [Constants.ProfilingQuery.HOSTS_SHOWN]
 * and then `+N`; `TYPES` shows only short names, so each passes to `--type`. No service prints the
 * window and [ProfilingSourcesText].
 *
 * @property window the window the rows cover.
 * @property zone the zone times print in.
 * @property host the `--host` filter, or null for every host.
 */
class ProfilingServicesReport(
    private val window: TimeWindow,
    private val zone: ZoneId,
    private val host: String? = null,
) {
    /** The report of [services], in the order given, as one string. */
    fun render(services: List<ServiceProfiles>): String =
        when {
            services.isEmpty() -> "No service sent profiles${fromHost()} ${between()}.\n${ProfilingSourcesText.TEXT}"
            else -> {
                val noun = if (services.size == 1) "service" else "services"
                listOf(
                    "${services.size} $noun sent profiles${fromHost()} ${between()}.",
                    "",
                    TABLE.render(services.map(::row)),
                ).joinToString("\n")
            }
        }

    private fun row(service: ServiceProfiles): List<String> =
        listOf(
            service.service?.let(TerminalText::printable) ?: NONE,
            hosts(service.hosts),
            service.profilers.joinToString(",") { TerminalText.printable(it) },
            service.kinds.joinToString(",") { it.shortName }.ifEmpty { NONE },
        )

    private fun hosts(hosts: List<String>): String {
        val shown = hosts.take(Constants.ProfilingQuery.HOSTS_SHOWN).map(TerminalText::printable)
        val more = hosts.size - shown.size
        return (shown + listOfNotNull(if (more > 0) "+$more" else null)).joinToString(",").ifEmpty { NONE }
    }

    private fun fromHost(): String = host?.let { " from host ${TerminalText.printable(it)}" }.orEmpty()

    private fun between(): String = "between ${window.start.describeIn(zone)} and ${window.end.describeIn(zone)}"

    private companion object {
        const val NONE = "-"
        val TABLE =
            TextTable(
                listOf(
                    TextTable.Column("SERVICE"),
                    TextTable.Column("HOSTS"),
                    TextTable.Column("PROFILERS"),
                    TextTable.Column("TYPES"),
                ),
            )
    }
}
