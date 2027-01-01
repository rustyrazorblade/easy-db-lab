package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.commands.readout.TerminalText
import com.rustyrazorblade.easydblab.commands.readout.TextTable
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.tracing.AggregateGroup
import com.rustyrazorblade.easydblab.services.tracing.SpanDuration
import com.rustyrazorblade.easydblab.services.tracing.SpanExemplar
import com.rustyrazorblade.easydblab.services.tracing.SpanGrouping
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToLong

/**
 * One printed row of `tracing aggregate`: a group of spans with its count, its rate and error
 * share over the window, its percentiles read from the histogram buckets, and its slowest sampled
 * span, which is read only for the rows that are shown ([exemplar] is null until then, and when the
 * metrics store holds none). The one place the row arithmetic lives, so the table and the JSON
 * print the same numbers.
 */
data class AggregateRow(
    /** The group's key; [AggregateGroup.NO_VALUE] (empty) for spans with no value for the label. */
    val key: String,
    /** The group's span count, rounded to whole spans. */
    val count: Long,
    val ratePerSecond: Double,
    val errorCount: Double,
    val errorPercent: Double,
    val p50: SpanDuration,
    val p95: SpanDuration,
    val p99: SpanDuration,
    val maxBucket: SpanDuration,
    val exemplar: SpanExemplar? = null,
) {
    /** What the group of spans with no value for the label is called in the output. */
    val label: String get() = key.ifEmpty { NO_VALUE_LABEL }

    /** Builds rows from groups. */
    companion object {
        /** The printed name of the [AggregateGroup.NO_VALUE] group. */
        const val NO_VALUE_LABEL = "(none)"

        private const val PERCENT = 100.0
        private const val MEDIAN = 0.5
        private const val P95 = 0.95
        private const val P99 = 0.99

        /**
         * The row of [group] over a window of [windowSeconds], or null when the group holds no span
         * (it has no percentile, and its error share is not defined).
         */
        fun of(
            group: AggregateGroup,
            windowSeconds: Double,
        ): AggregateRow? {
            val count = group.buckets.count
            if (count <= 0.0) return null
            return AggregateRow(
                key = group.key,
                count = count.roundToLong(),
                ratePerSecond = count / windowSeconds,
                errorCount = group.errorCount,
                errorPercent = group.errorCount * PERCENT / count,
                p50 = group.buckets.quantile(MEDIAN) ?: return null,
                p95 = group.buckets.quantile(P95) ?: return null,
                p99 = group.buckets.quantile(P99) ?: return null,
                maxBucket = group.buckets.maxBucket ?: return null,
            )
        }

        /** The rows of [groups] over [window]; a group with no span has none. */
        fun allOf(
            groups: List<AggregateGroup>,
            window: TimeWindow,
        ): List<AggregateRow> {
            val seconds = Duration.between(window.start, window.end).toMillis() / MILLIS_PER_SECOND
            return groups.mapNotNull { of(it, seconds) }
        }

        private const val MILLIS_PER_SECOND = 1000.0
    }
}

/** The orders `tracing aggregate --sort` accepts, by the name the user types. Every order is descending, ties by key. */
enum class AggregateSort(
    val cliName: String,
    private val order: Comparator<AggregateRow>,
) {
    /** The slowest 99th percentile first; a value above the top bucket ranks above every value inside it. */
    P99("p99", compareByDescending<AggregateRow> { rank(it.p99) }),

    /** The most spans per second first. */
    RATE("rate", compareByDescending<AggregateRow> { it.ratePerSecond }),

    /** The highest error percentage first, then the most error spans. */
    ERRORS("errors", compareByDescending<AggregateRow> { it.errorPercent }.thenByDescending { it.errorCount }),
    ;

    /** [rows] in this order, ties by key ascending. */
    fun sort(rows: List<AggregateRow>): List<AggregateRow> = rows.sortedWith(order.thenBy { it.label })

    private companion object {
        fun rank(duration: SpanDuration): Double =
            when (duration) {
                is SpanDuration.Within -> duration.ms
                is SpanDuration.AboveTop -> Double.POSITIVE_INFINITY
            }
    }
}

/**
 * How `tracing aggregate` prints a histogram duration: [DurationText] with the zeros of a whole
 * number dropped (`800ms`, `10s`), and the `>` form for a value above the top bucket. The same
 * text for a percentile, a bucket bound and the range in the header.
 */
object BucketText {
    private const val NANOS_PER_MILLI = 1_000_000.0

    /** [ms] milliseconds in the unit its range uses, with no trailing zero decimals. */
    fun ms(ms: Double): String {
        val text = DurationText.format(Duration.ofNanos((ms * NANOS_PER_MILLI).roundToLong()))
        val unit = text.takeLastWhile { !it.isDigit() }
        val number = text.dropLast(unit.length)
        return (if ('.' in number) number.trimEnd('0').trimEnd('.') else number) + unit
    }

    /** A percentile as the table prints it: `4.3ms`, or `>10s` above the top bucket. */
    fun of(duration: SpanDuration): String =
        when (duration) {
            is SpanDuration.Within -> ms(duration.ms)
            is SpanDuration.AboveTop -> ">${ms(duration.topMs)}"
        }

    /** The bucket the slowest span fell in as the table prints it: `≤800ms`, or `>10s`. */
    fun maxBucket(duration: SpanDuration): String =
        when (duration) {
            is SpanDuration.Within -> "≤${ms(duration.ms)}"
            is SpanDuration.AboveTop -> of(duration)
        }
}

/**
 * The text `tracing aggregate` prints for rows: a header that says where the percentiles come
 * from, the table, `+N more groups` when `--limit` cut the list, and a footer that says the counts
 * are of sampled spans and prints the ready `tracing get` command for the exemplar of the first
 * shown row that has one. When groups hold spans but none can be read, [unreadable] names them.
 *
 * @property window the window the counts cover.
 * @property zone the zone times print in.
 * @property service the service the rows belong to.
 * @property by the label the spans were grouped by.
 * @property sort the order the rows are in.
 */
class AggregateReport(
    private val window: TimeWindow,
    private val zone: ZoneId,
    private val service: String,
    private val by: SpanGrouping,
    private val sort: AggregateSort,
) {
    /**
     * The report of the [shown] rows, already in order and cut by `--limit`, with [omitted] more
     * groups left out, whose histograms have the finite bucket bounds [boundsMs]. The groups
     * [unreadableKeys] hold spans but no finite bucket, so they have no row; the footer names them.
     */
    fun render(
        shown: List<AggregateRow>,
        omitted: Int,
        boundsMs: List<Double>,
        unreadableKeys: List<String> = emptyList(),
    ): String =
        listOfNotNull(
            header(boundsMs),
            TABLE.render(shown.map(::cells)),
            if (omitted > 0) "+$omitted more groups" else null,
            "",
            footer(shown),
            if (unreadableKeys.isEmpty()) null else "${groupsLeftOut(unreadableKeys)}.",
        ).joinToString("\n")

    /**
     * What prints when the groups [keys] hold spans but none has a finite bucket, so no row can be
     * read: the groups by name, instead of a false "no span metrics".
     */
    fun unreadable(keys: List<String>): String =
        "${TerminalText.printable(service)} sent spans between ${window.start.describeIn(zone)} and " +
            "${window.end.describeIn(zone)}, but no group has a finite histogram bucket, so none has a percentile. " +
            "${groupsLeftOut(keys)}."

    private fun groupsLeftOut(keys: List<String>): String =
        "Groups left out: ${keys.joinToString(", ") { TerminalText.printable(it.ifEmpty { AggregateRow.NO_VALUE_LABEL }) }}"

    private fun header(boundsMs: List<Double>): String {
        val source =
            when (val top = boundsMs.maxOrNull()) {
                null -> "Percentiles are read from histogram buckets."
                else ->
                    "Percentiles are read from histogram buckets (${BucketText.ms(boundsMs.min())} to ${BucketText.ms(top)}); " +
                        ">${BucketText.ms(top)} means above the top bucket."
            }
        return "${TerminalText.printable(service)} by ${by.option}, sorted by ${sort.cliName}.\n$source"
    }

    private fun cells(row: AggregateRow): List<String> =
        listOf(
            TerminalText.printable(row.label),
            row.count.toString(),
            String.format(Locale.ROOT, "%.2f", row.ratePerSecond),
            String.format(Locale.ROOT, "%.1f", row.errorPercent),
            BucketText.of(row.p50),
            BucketText.of(row.p95),
            BucketText.of(row.p99),
            BucketText.maxBucket(row.maxBucket),
            row.exemplar?.traceId ?: NO_EXEMPLAR,
        )

    private fun footer(shown: List<AggregateRow>): String {
        val between = "between ${window.start.describeIn(zone)} and ${window.end.describeIn(zone)}"
        val counts = "Spans sent $between. ${Constants.Tracing.SPAN_COUNT_NOTE}"
        val top = shown.firstOrNull { it.exemplar != null }
        val exemplar = top?.exemplar ?: return counts
        return "$counts\nSlowest sampled trace of ${TerminalText.printable(top.label)}: ${command(exemplar.traceId, exemplar.time)}"
    }

    private fun command(
        traceId: String,
        time: Instant,
    ): String = TraceGetHint.command(traceId, time, Duration.ZERO)

    private companion object {
        const val NO_EXEMPLAR = "-"

        val TABLE =
            TextTable(
                listOf(
                    TextTable.Column("GROUP"),
                    TextTable.Column("COUNT", TextTable.Alignment.RIGHT),
                    TextTable.Column("RATE/S", TextTable.Alignment.RIGHT),
                    TextTable.Column("ERR%", TextTable.Alignment.RIGHT),
                    TextTable.Column("P50", TextTable.Alignment.RIGHT),
                    TextTable.Column("P95", TextTable.Alignment.RIGHT),
                    TextTable.Column("P99", TextTable.Alignment.RIGHT),
                    TextTable.Column("MAX BUCKET", TextTable.Alignment.RIGHT),
                    TextTable.Column("EXEMPLAR"),
                ),
            )
    }
}
