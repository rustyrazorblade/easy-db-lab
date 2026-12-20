package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.TimeWindowOptions
import com.rustyrazorblade.easydblab.commands.tracing.json.SearchJson
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeParser
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.tracing.DurationSortSearch
import com.rustyrazorblade.easydblab.services.tracing.SpanBucketsUnavailable
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.ITypeConverter
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import picocli.CommandLine.TypeConversionException
import java.time.Clock
import java.time.Duration
import java.time.ZoneId

/**
 * Searches this cluster's traces in Tempo, by service and filters or by a raw query.
 *
 * Without `--query` the search is scoped to the current cluster, because clusters in one tenant
 * share Tempo's store. `--query` is sent unchanged and is refused with any filter option, so what
 * the user typed is what runs. `--sort duration` finds the slowest through [DurationSortSearch]
 * and prints its footer ([SlowestFooter]). A read-only display command: it prints with `println` and emits no
 * event; a backend failure is printed and exits non-zero.
 *
 * Examples:
 * ```
 * easy-db-lab tracing search -s cassandra-easy-stress --errors
 * easy-db-lab tracing search -s cassandra-easy-stress --host app1 --since 6h -n 50
 * easy-db-lab tracing search -s cassandra-easy-stress --operation read --sort duration
 * easy-db-lab tracing search --query '{ resource.service.name = "cassandra-easy-stress" }'
 * ```
 */
@RequireProfileSetup
@RequiresProxy
@Command(
    name = "search",
    description = ["Search this cluster's traces in Tempo"],
)
class TracingSearch : PicoBaseCommand() {
    private val traceQueryService: TraceQueryService by inject()
    private val spanMetrics: SpanMetricsReader by inject()
    private val durationSort: DurationSortSearch by inject()
    private val clock: Clock by inject()
    private val zone: ZoneId by inject()

    @Option(names = ["--service", "-s"], description = ["Service name (required without --query)"])
    var service: String? = null

    @Option(names = ["--operation"], description = ["Span operation name"])
    var operation: String? = null

    @Option(names = ["--min-duration"], description = ["Trace duration at least this: 500ms, 1h30m (a unit is ms, s, m, h, d or w)"])
    var minDuration: String? = null

    @Option(names = ["--max-duration"], description = ["Trace duration at most this"])
    var maxDuration: String? = null

    @Option(names = ["--errors"], description = ["Only traces that hold an error span anywhere"])
    var errors: Boolean = false

    @Option(
        names = ["--attr"],
        description = [
            "Attribute equals value, as key=value; repeatable. The key is the attribute's own name, with no " +
                "span. or resource. prefix. An integer, a decimal, true or false " +
                "is matched as that type, anything else as a string",
        ],
    )
    var attributes: Map<String, String> = linkedMapOf()

    @Option(names = ["--host"], description = ["host.name of a span: the node alias (db0, app1)"])
    var host: String? = null

    @Option(names = ["--limit", "-n"], description = ["Most traces to return (default: 20)"])
    var limit: Int = Constants.Tracing.DEFAULT_LIMIT

    @Option(
        names = ["--sort"],
        description = [
            "recent: the newest matching traces (default); duration: the slowest, searched above a floor " +
                "read from span metrics, in at most 3 searches (--limit at most 500)",
        ],
        converter = [SearchSortConverter::class],
    )
    var sort: SearchSort = SearchSort.RECENT

    @Option(
        names = ["--query", "-q"],
        description = [
            "Raw TraceQL, sent unchanged (not scoped to this cluster); not with any filter option. " +
                "HOSTS shows - unless the query selects the host: end it with | select(resource.host.name)",
        ],
    )
    var rawQuery: String? = null

    @Option(names = ["--json"], description = ["Print the tracing.search.v1 JSON"])
    var json: Boolean = false

    @Mixin
    var window = TimeWindowOptions()

    override fun execute() {
        requireLocalTelemetryStack("tracing search")

        val criteria = criteria()
        if (limit <= 0) failWith("--limit must be positive, not $limit.")
        val searchWindow = readingTime { window.resolve(clock, zone) }

        if (sort == SearchSort.DURATION && limit > Constants.Tracing.DURATION_SORT_SAMPLE) {
            failWith("--limit $limit is above ${Constants.Tracing.DURATION_SORT_SAMPLE}, the most traces --sort duration reads.")
        }

        val (result, slowestFooter) =
            when (sort) {
                SearchSort.RECENT -> search(TraceSearchRequest(criteria, searchWindow, limit, sort.order), searchWindow) to null
                SearchSort.DURATION -> slowest(criteria, searchWindow)
            }

        val notStarted = searchWindow.startsInOrAfterSecondOf(clock.instant())
        println(
            if (json) {
                SearchJson.of(searchWindow, result).encode()
            } else {
                SearchReport(
                    searchWindow,
                    zone,
                    limit,
                    newest = criteria is TraceCriteria.Filter && sort == SearchSort.RECENT,
                    notStarted = notStarted,
                    slowestFooter = slowestFooter,
                ).render(result)
            },
        )
        if (!json && !notStarted && result.traces.isEmpty()) printServicesHint(searchWindow)
    }

    private fun search(
        request: TraceSearchRequest,
        searchWindow: TimeWindow,
    ): TraceSearchResult {
        val result = traceQueryService.search(request)
        return result.getOrElse { failWith(TracingFailureText.of(it, searchWindow, zone), it) }
    }

    /**
     * The slowest traces and the footer that says how they were found. A window that has not
     * started holds no trace yet, so neither Mimir nor Tempo is asked.
     */
    private fun slowest(
        criteria: TraceCriteria,
        searchWindow: TimeWindow,
    ): Pair<TraceSearchResult, String?> {
        if (searchWindow.startsInOrAfterSecondOf(clock.instant())) return TraceSearchResult(emptyList(), inspectedBytes = null) to null
        val slowest =
            durationSort
                .search(criteria, searchWindow, limit)
                .getOrElse { failure ->
                    when (failure) {
                        is SpanBucketsUnavailable ->
                            failWith(
                                "span-duration buckets unavailable: " +
                                    TracingFailureText.of(failure.cause, searchWindow, zone, BUCKET_READ),
                                failure,
                            )
                        else -> failWith(TracingFailureText.of(failure, searchWindow, zone), failure)
                    }
                }
        return slowest.result to SlowestFooter.of(slowest.outcome, slowest.result.traces.size)
    }

    /**
     * After an empty text search, lists the services that sent spans over [searchWindow], widened to
     * at least [Constants.Tracing.MIN_METRICS_WINDOW] before its end, so "no traces" and "wrong
     * name" differ. A failed read prints why and fails the command.
     */
    private fun printServicesHint(searchWindow: TimeWindow) {
        val hintWindow =
            TimeWindow(minOf(searchWindow.start, searchWindow.end.minus(Constants.Tracing.MIN_METRICS_WINDOW)), searchWindow.end)
        val services =
            spanMetrics
                .services(clusterState.clusterLabelName(), hintWindow)
                .getOrElse {
                    failWith(
                        "service list unavailable: ${TracingFailureText.brief(it)} over ${hintWindow.describeIn(zone)}",
                        it,
                    )
                }
        println(ServicesHint(hintWindow, zone).render(services))
    }

    /** The structured filter, or the raw query alone; a raw query with any filter option fails, naming them. */
    private fun criteria(): TraceCriteria =
        when (val query = rawQuery) {
            null -> filter()
            else -> {
                val conflicting = filterOptions().filter { (_, isSet) -> isSet }.map { (name, _) -> name }
                if (conflicting.isNotEmpty()) {
                    failWith(
                        "--query cannot be combined with ${conflicting.joinToString(", ")}: put those conditions in the query instead.",
                    )
                }
                TraceCriteria.Native(query)
            }
        }

    private fun filter(): TraceCriteria.Filter {
        val serviceName = service ?: failWith("--service (-s) is required unless --query is given.")
        val min = minDuration?.let { duration("--min-duration", it) }
        val max = maxDuration?.let { duration("--max-duration", it) }
        if (min != null && max != null && min > max) {
            failWith("--min-duration $minDuration is longer than --max-duration $maxDuration, so no trace can match.")
        }
        if (attributes.keys.any { it.isBlank() }) failWith("--attr needs a key before '=', as key=value.")
        return TraceCriteria.Filter(
            cluster = clusterState.clusterLabelName(),
            service = serviceName,
            operation = operation,
            minDuration = min,
            maxDuration = max,
            errorsOnly = errors,
            attributes = attributes,
            host = host,
        )
    }

    /**
     * Every filter option, with whether the user set it. A new filter option adds one pair, and the
     * `--query` conflict check names it with no other change.
     */
    private fun filterOptions(): List<Pair<String, Boolean>> =
        listOf(
            "--service" to (service != null),
            "--operation" to (operation != null),
            "--min-duration" to (minDuration != null),
            "--max-duration" to (maxDuration != null),
            "--errors" to errors,
            "--attr" to attributes.isNotEmpty(),
            "--host" to (host != null),
        )

    /** [text] as the duration [option] names; one longer than the nanoseconds a query carries fail. */
    private fun duration(
        option: String,
        text: String,
    ): Duration {
        val duration = readingTime("$option: ") { TimeParser(clock, zone).parseDuration(text) }
        if (duration > LONGEST_DURATION) failWith("$option: '$text' is longer than a trace can last (about 292 years).")
        return duration
    }

    private companion object {
        /** The longest duration a TraceQL bound carries: its nanoseconds must fit in a `Long`. */
        val LONGEST_DURATION: Duration = Duration.ofNanos(Long.MAX_VALUE)

        /** The [TracingFailureText] name of the span-duration bucket read. */
        const val BUCKET_READ = "bucket read"
    }
}

/** The orders `tracing search --sort` accepts, by the name the user types. */
enum class SearchSort(
    val cliName: String,
    val order: TraceOrder,
) {
    /** The newest matching traces in the window. */
    RECENT("recent", TraceOrder.RECENT),

    /** The slowest matching traces, searched above duration floors read from span metrics. */
    DURATION("duration", TraceOrder.ANY),
}

/** Reads `--sort` by [SearchSort.cliName], so the user types `recent`, not the enum's name. */
class SearchSortConverter : ITypeConverter<SearchSort> {
    override fun convert(value: String): SearchSort =
        SearchSort.entries.firstOrNull { it.cliName == value }
            ?: throw TypeConversionException("'$value' is not a sort; use ${SearchSort.entries.joinToString(", ") { it.cliName }}.")
}
