package com.rustyrazorblade.easydblab.commands.tracing.json

import com.rustyrazorblade.easydblab.commands.readout.WindowJson
import com.rustyrazorblade.easydblab.commands.readout.readoutJson
import com.rustyrazorblade.easydblab.commands.tracing.AggregateRow
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.tracing.SpanDuration
import kotlinx.serialization.Serializable

/**
 * What `tracing aggregate --json` prints: the `tracing.aggregate.v1` schema documented in
 * `docs/reference/commands.md`. It is our own shape, so a script that reads it does not break when
 * the metrics backend changes. Every field is always present (null when unknown), and a changed
 * field is a new schema version. Every `ms`, `ratePerSecond` and `errorPercent` is rounded to three
 * decimals, so the same histograms always print the same text; `aboveMs` and `bucketBoundsMs` are
 * bucket bounds and are printed as they are.
 */
@Serializable
data class AggregateJson(
    val schema: String,
    val service: String,
    val by: String,
    val sort: String,
    val window: WindowJson,
    val bucketBoundsMs: List<Double>,
    val groups: List<GroupJson>,
) {
    /** This object as the pretty-printed JSON the command prints. */
    fun encode(): String = readoutJson.encodeToString(serializer(), this)

    /**
     * A duration read from a histogram: [ms] when it is inside the finite buckets, or [aboveMs],
     * the top finite bound, when it is above them. Exactly one is set.
     */
    @Serializable
    data class DurationJson(
        val ms: Double?,
        val aboveMs: Double?,
    )

    /**
     * One group of spans with its counts, percentiles and slowest sampled span. The [key] is null
     * for the spans with no value for the label, so it never equals a real value such as `(none)`.
     */
    @Serializable
    data class GroupJson(
        val key: String?,
        val count: Long,
        val ratePerSecond: Double,
        val errorPercent: Double,
        val p50: DurationJson,
        val p95: DurationJson,
        val p99: DurationJson,
        val maxBucket: DurationJson,
        val exemplarTraceId: String?,
        val exemplarTime: String?,
    )

    /** What an aggregate read: the [service], the label it was grouped [by], the [sort] order and the [window]. */
    data class Scope(
        val service: String,
        val by: String,
        val sort: String,
        val window: TimeWindow,
    )

    /** Builds the JSON of an aggregate. */
    companion object {
        /** The [rows] of the aggregate [scope] names, read from histograms with the finite bucket bounds [boundsMs]. */
        fun of(
            scope: Scope,
            boundsMs: List<Double>,
            rows: List<AggregateRow>,
        ): AggregateJson =
            AggregateJson(
                schema = Constants.Tracing.AGGREGATE_JSON_SCHEMA,
                service = scope.service,
                by = scope.by,
                sort = scope.sort,
                window = WindowJson.of(scope.window),
                bucketBoundsMs = boundsMs,
                groups = rows.map(::group),
            )

        private fun group(row: AggregateRow): GroupJson =
            GroupJson(
                key = row.key.ifEmpty { null },
                count = row.count,
                ratePerSecond = rounded(row.ratePerSecond),
                errorPercent = rounded(row.errorPercent),
                p50 = duration(row.p50),
                p95 = duration(row.p95),
                p99 = duration(row.p99),
                maxBucket = duration(row.maxBucket),
                exemplarTraceId = row.exemplar?.traceId,
                exemplarTime = row.exemplar?.time?.toString(),
            )

        private const val DECIMALS_FACTOR = 1000.0

        private fun rounded(value: Double): Double = Math.round(value * DECIMALS_FACTOR) / DECIMALS_FACTOR

        private fun duration(duration: SpanDuration): DurationJson =
            when (duration) {
                is SpanDuration.Within -> DurationJson(ms = rounded(duration.ms), aboveMs = null)
                is SpanDuration.AboveTop -> DurationJson(ms = null, aboveMs = duration.topMs)
            }
    }
}
