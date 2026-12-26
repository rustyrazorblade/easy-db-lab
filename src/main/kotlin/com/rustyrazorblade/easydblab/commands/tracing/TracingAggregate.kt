package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.TimeWindowOptions
import com.rustyrazorblade.easydblab.commands.readout.TerminalText
import com.rustyrazorblade.easydblab.commands.tracing.json.AggregateJson
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.tracing.AggregateGroup
import com.rustyrazorblade.easydblab.services.tracing.AggregateQuery
import com.rustyrazorblade.easydblab.services.tracing.SpanGrouping
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.ITypeConverter
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import picocli.CommandLine.TypeConversionException
import java.time.Clock
import java.time.ZoneId

/**
 * Summarizes one service's spans by a label (operation by default): per group the span count and
 * rate, the error share, and the p50, p95 and p99 read from the span-duration histograms, with the
 * slowest sampled span's trace ID. The numbers come from span metrics in Mimir, so they are of
 * sampled spans and the percentiles are bucket estimates; a value above the top bucket prints `>10s`.
 * A read-only display command: it prints with `println` and emits no event; a backend failure is
 * printed and exits non-zero.
 *
 * Examples:
 * ```
 * easy-db-lab tracing aggregate -s cassandra-easy-stress
 * easy-db-lab tracing aggregate -s cassandra-easy-stress --by host --sort rate --since 6h
 * easy-db-lab tracing aggregate -s cassandra-easy-stress --json
 * ```
 */
@RequireProfileSetup
@RequiresProxy
@Command(
    name = "aggregate",
    description = ["Summarize a service's spans by operation or another label: rate, errors, percentiles"],
)
class TracingAggregate : PicoBaseCommand() {
    private val spanMetrics: SpanMetricsReader by inject()
    private val clock: Clock by inject()
    private val zone: ZoneId by inject()

    @Option(names = ["--service", "-s"], required = true, description = ["Service name"])
    var service: String = ""

    @Option(
        names = ["--by"],
        description = ["Label to group by: operation (default), status, method, route, http-status, db-system, host"],
        converter = [SpanGroupingConverter::class],
    )
    var by: SpanGrouping = SpanGrouping.OPERATION

    @Option(
        names = ["--sort"],
        description = ["p99 (default): the slowest first; rate: the busiest first; errors: the highest error percentage first"],
        converter = [AggregateSortConverter::class],
    )
    var sort: AggregateSort = AggregateSort.P99

    @Option(names = ["--limit", "-n"], description = ["Most groups to list (default: 20, at most 500)"])
    var limit: Int = Constants.Tracing.DEFAULT_LIMIT

    @Option(names = ["--json"], description = ["Print the tracing.aggregate.v1 JSON instead of the table; --limit applies"])
    var json: Boolean = false

    @Mixin
    var window = TimeWindowOptions()

    override fun execute() {
        requireLocalTelemetryStack("tracing aggregate")
        if (limit <= 0) failWith("--limit must be positive, not $limit.")
        if (limit > Constants.Tracing.MAX_AGGREGATE_GROUPS) {
            failWith("--limit $limit is above ${Constants.Tracing.MAX_AGGREGATE_GROUPS}, the most groups tracing aggregate lists.")
        }
        val readWindow = readingTime { window.resolve(clock, zone) }

        val query = AggregateQuery(clusterState.clusterLabelName(), service, readWindow, by)
        val groups =
            spanMetrics
                .aggregate(query)
                .getOrElse { failWith(TracingFailureText.of(it, readWindow, zone, AGGREGATE_READ), it) }

        val rows = sort.sort(AggregateRow.allOf(groups, readWindow))
        val shown = withExemplars(query, groups, rows.take(limit))

        val report = AggregateReport(readWindow, zone, service, by, sort)
        when {
            json -> {
                val scope = AggregateJson.Scope(service, by.option, sort.cliName, readWindow)
                println(AggregateJson.of(scope, finiteBoundsMs(groups), shown).encode())
            }
            rows.isNotEmpty() -> {
                val readable = rows.map(AggregateRow::key).toSet()
                val unreadable = groups.filter { it.buckets.count > 0.0 && it.key !in readable }.map { it.key }
                println(report.render(shown, rows.size - shown.size, finiteBoundsMs(groups), unreadable))
            }
            else -> printUnreadableOrEmpty(report, groups, readWindow)
        }
    }

    /** No row to show: spans that no bucket can place are reported by key; with no spans at all, [printEmpty]. */
    private fun printUnreadableOrEmpty(
        report: AggregateReport,
        groups: List<AggregateGroup>,
        readWindow: TimeWindow,
    ) {
        val withSpans = groups.filter { it.buckets.count > 0.0 }.map { it.key }
        if (withSpans.isNotEmpty()) println(report.unreadable(withSpans)) else printEmpty(readWindow)
    }

    /**
     * The [shown] rows with their exemplars, read for those groups only, so `--limit` also bounds
     * the exemplar lookup. No row shown asks for none. A failed lookup fails the command.
     */
    private fun withExemplars(
        query: AggregateQuery,
        groups: List<AggregateGroup>,
        shown: List<AggregateRow>,
    ): List<AggregateRow> {
        if (shown.isEmpty()) return shown
        val keys = shown.map { it.key }.toSet()
        val exemplars =
            spanMetrics
                .exemplars(query, groups.filter { it.key in keys })
                .getOrElse { failWith(TracingFailureText.of(it, query.window, zone, AGGREGATE_READ), it) }
        return shown.map { it.copy(exemplar = exemplars[it.key]) }
    }

    /** No span metrics: says so, then lists the services that did send spans, so a wrong name is clear. */
    private fun printEmpty(readWindow: TimeWindow) {
        val services =
            spanMetrics
                .services(clusterState.clusterLabelName(), readWindow)
                .getOrElse { failWith(TracingFailureText.of(it, readWindow, zone, SERVICE_LIST), it) }
        println(
            "No span metrics for ${TerminalText.printable(service)} between " +
                "${readWindow.start.describeIn(zone)} and ${readWindow.end.describeIn(zone)}.\n" +
                ServicesHint(readWindow, zone).render(services),
        )
    }

    /** Every finite bucket bound of the histograms, smallest first, once. */
    private fun finiteBoundsMs(groups: List<AggregateGroup>): List<Double> =
        groups
            .flatMap { group -> group.buckets.buckets.map { it.bound } }
            .filter { it.isFinite() }
            .distinct()
            .sorted()

    private companion object {
        const val AGGREGATE_READ = "span aggregate"
        const val SERVICE_LIST = "service list"
    }
}

/** Reads `--by` by [SpanGrouping.option]; any other value, including `service`, is a usage error that lists the valid ones. */
class SpanGroupingConverter : ITypeConverter<SpanGrouping> {
    override fun convert(value: String): SpanGrouping =
        SpanGrouping.entries.firstOrNull { it.option == value }
            ?: throw TypeConversionException(
                "'$value' is not a label to group by; use ${SpanGrouping.entries.joinToString(", ") { it.option }}.",
            )
}

/** Reads `--sort` by [AggregateSort.cliName]. */
class AggregateSortConverter : ITypeConverter<AggregateSort> {
    override fun convert(value: String): AggregateSort =
        AggregateSort.entries.firstOrNull { it.cliName == value }
            ?: throw TypeConversionException(
                "'$value' is not a sort; use ${AggregateSort.entries.joinToString(", ") { it.cliName }}.",
            )
}
