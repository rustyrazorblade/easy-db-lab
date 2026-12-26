package com.rustyrazorblade.easydblab.commands.readout

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Duration

/**
 * The window a read-out command (`tracing`, `profiling`) read, as its JSON schemas print it: both
 * ends as ISO-8601 UTC instants. Shared by every such schema so each prints its window the same way.
 */
@Serializable
data class WindowJson(
    val start: String,
    val end: String,
) {
    /** Builds the JSON of a window. */
    companion object {
        /** [window]'s ends as ISO-8601 UTC. */
        fun of(window: TimeWindow): WindowJson = WindowJson(window.start.toString(), window.end.toString())
    }
}

/** [duration] in milliseconds, with the fraction kept, for the schemas' `durationMs` fields. */
internal fun durationMs(duration: Duration): Double = duration.toNanos() / Constants.Time.NANOS_PER_MILLI.toDouble()

/**
 * The encoder every read-out `--json` output goes through: pretty-printed, and nulls written out,
 * so every field of a schema is always present.
 */
internal val readoutJson: Json =
    Json {
        prettyPrint = true
        explicitNulls = true
        encodeDefaults = true
    }
