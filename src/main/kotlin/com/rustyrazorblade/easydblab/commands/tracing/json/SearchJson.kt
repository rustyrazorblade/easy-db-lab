package com.rustyrazorblade.easydblab.commands.tracing.json

import com.rustyrazorblade.easydblab.commands.readout.WindowJson
import com.rustyrazorblade.easydblab.commands.readout.durationMs
import com.rustyrazorblade.easydblab.commands.readout.readoutJson
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.TraceSummary
import kotlinx.serialization.Serializable

/**
 * What `tracing search --json` prints: the `tracing.search.v1` schema documented in
 * `docs/reference/commands.md`. It is our own shape, never the backend's, so a script that reads
 * it does not break when the backend changes. Every field is always present (null when unknown),
 * and a changed field is a new schema version.
 */
@Serializable
data class SearchJson(
    val schema: String,
    val window: WindowJson,
    val traces: List<TraceJson>,
    val inspectedBytes: Long?,
) {
    /** This object as the pretty-printed JSON the command prints. */
    fun encode(): String = readoutJson.encodeToString(serializer(), this)

    /** One trace of the search, as [TraceSummary] holds it, with times as ISO-8601 UTC and the duration in milliseconds. */
    @Serializable
    data class TraceJson(
        val traceId: String,
        val start: String,
        val rootService: String?,
        val rootOperation: String?,
        val durationMs: Double,
        val spanCount: Int?,
        val errorSpanCount: Int?,
        val hosts: List<String>,
        val moreHosts: Boolean,
    )

    /** Builds the JSON of a search. */
    companion object {
        /** The search's [result] over [window]. */
        fun of(
            window: TimeWindow,
            result: TraceSearchResult,
        ): SearchJson =
            SearchJson(
                schema = Constants.Tracing.SEARCH_JSON_SCHEMA,
                window = WindowJson.of(window),
                traces = result.traces.map(::traceJson),
                inspectedBytes = result.inspectedBytes,
            )

        private fun traceJson(trace: TraceSummary): TraceJson =
            TraceJson(
                traceId = trace.traceId,
                start = trace.start.toString(),
                rootService = trace.rootService,
                rootOperation = trace.rootOperation,
                durationMs = durationMs(trace.duration),
                spanCount = trace.spanCount,
                errorSpanCount = trace.errorSpanCount,
                hosts = trace.hosts,
                moreHosts = trace.moreHosts,
            )
    }
}
