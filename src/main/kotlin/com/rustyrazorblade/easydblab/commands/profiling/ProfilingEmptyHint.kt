package com.rustyrazorblade.easydblab.commands.profiling

import com.rustyrazorblade.easydblab.commands.readout.TerminalText
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import java.time.ZoneId

/**
 * What a `profiling` read that found nothing prints: one line naming the window and the filters the
 * user gave, then where to see which services did send profiles. `top`, `tree` and `diff` share it,
 * so every empty answer points the same way.
 */
object ProfilingEmptyHint {
    /** The command that lists what sent profiles. */
    const val SERVICES_COMMAND = "easy-db-lab profiling services"

    /**
     * The hint for a read over [window] with [filters] (such as `service cassandra`, `host db0`),
     * in the order given; no filter names only the window.
     */
    fun render(
        window: TimeWindow,
        zone: ZoneId,
        filters: List<String> = emptyList(),
    ): String {
        val matched = if (filters.isEmpty()) "" else " matched ${filters.joinToString(", ") { TerminalText.printable(it) }}"
        return """
            |No profiles$matched between ${window.start.describeIn(zone)} and ${window.end.describeIn(zone)}.
            |See which services sent profiles: $SERVICES_COMMAND
            """.trimMargin()
    }
}
