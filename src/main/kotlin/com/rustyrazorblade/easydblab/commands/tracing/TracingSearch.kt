package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.TimeWindowOptions
import com.rustyrazorblade.easydblab.commands.describeIn
import com.rustyrazorblade.easydblab.commands.tracing.json.SearchJson
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeParseException
import com.rustyrazorblade.easydblab.common.TimeParser
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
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
 * the user typed is what runs. A read-only display command: it prints with `println` and emits no
 * event; a backend failure is printed and exits non-zero.
 *
 * Examples:
 * ```
 * easy-db-lab tracing search -s cassandra-easy-stress --errors
 * easy-db-lab tracing search -s cassandra-easy-stress --host app1 --since 6h -n 50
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
            "Span attribute equals value, as key=value; repeatable. An integer, a decimal, true or false " +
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
        description = ["recent: the newest matching traces (default)"],
        converter = [SearchSortConverter::class],
    )
    var sort: SearchSort = SearchSort.RECENT

    @Option(
        names = ["--query", "-q"],
        description = ["Raw TraceQL, sent unchanged (not scoped to this cluster); not with any filter option"],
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
        val searchWindow = window.resolve(clock, zone)

        val result =
            traceQueryService
                .search(TraceSearchRequest(criteria, searchWindow, limit, sort.order))
                .getOrElse { failWith(failureText(it, searchWindow), it) }

        println(
            if (json) {
                SearchJson.of(searchWindow, result).encode()
            } else {
                SearchReport(searchWindow, zone, limit, newest = criteria is TraceCriteria.Filter).render(result)
            },
        )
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

    private fun filter(): TraceCriteria.Filter =
        TraceCriteria.Filter(
            cluster = clusterState.clusterLabelName(),
            service = service ?: failWith("--service (-s) is required unless --query is given."),
            operation = operation,
            minDuration = minDuration?.let { duration("--min-duration", it) },
            maxDuration = maxDuration?.let { duration("--max-duration", it) },
            errorsOnly = errors,
            attributes = attributes,
            host = host,
        )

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

    private fun duration(
        option: String,
        text: String,
    ): Duration =
        try {
            TimeParser(clock, zone).parseDuration(text)
        } catch (e: TimeParseException) {
            failWith("$option: ${e.message}", e)
        }

    private fun failureText(
        failure: Throwable,
        searchWindow: TimeWindow,
    ): String =
        when (failure) {
            is TraceSearchException.TimedOut ->
                """
                |${failure.backend} did not finish the search of ${searchWindow.describeIn(zone)} in time.
                |Try a shorter --since, or a narrower filter (--operation, --host, --attr, --min-duration).
                """.trimMargin()
            is TraceSearchException.BackendError -> failure.message ?: "${failure.backend} search failed with status ${failure.status}."
            else -> "Trace search of ${searchWindow.describeIn(zone)} failed: ${failure.message ?: failure::class.simpleName}"
        }
}

/** The orders `tracing search --sort` accepts, by the name the user types. */
enum class SearchSort(
    val cliName: String,
    val order: TraceOrder,
) {
    /** The newest matching traces in the window. */
    RECENT("recent", TraceOrder.RECENT),
}

/** Reads `--sort` by [SearchSort.cliName], so the user types `recent`, not the enum's name. */
class SearchSortConverter : ITypeConverter<SearchSort> {
    override fun convert(value: String): SearchSort =
        SearchSort.entries.firstOrNull { it.cliName == value }
            ?: throw TypeConversionException("'$value' is not a sort; use ${SearchSort.entries.joinToString(", ") { it.cliName }}.")
}
