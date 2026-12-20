package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.TimeWindowOptions
import com.rustyrazorblade.easydblab.commands.tracing.json.GetJson
import com.rustyrazorblade.easydblab.common.TimeParser
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.TraceDetail
import com.rustyrazorblade.easydblab.services.TraceLookup
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.tracing.TraceTree
import com.rustyrazorblade.easydblab.services.tracing.TreeOptions
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters
import java.time.Clock
import java.time.Duration
import java.time.ZoneId

/**
 * Prints one trace from Tempo as a span tree: siblings with the same service and operation fold
 * into one line, and `--min-duration`, `--depth`, `--critical-path` and `--max-lines` keep a large
 * trace readable.
 *
 * The lookup is by ID across the tenant, bounded by the shared time window (the last hour unless
 * given). A trace of another cluster is marked as such; a partial trace carries Tempo's message.
 * A read-only display command: it prints with `println`, emits no event, and exits non-zero when
 * the trace is not found or the backend fails.
 *
 * Examples:
 * ```
 * easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --since 6h
 * easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --critical-path
 * easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --json
 * ```
 */
@RequireProfileSetup
@RequiresProxy
@Command(
    name = "get",
    description = ["Print one trace from Tempo as a folded span tree"],
)
class TracingGet : PicoBaseCommand() {
    private val traceQueryService: TraceQueryService by inject()
    private val clock: Clock by inject()
    private val zone: ZoneId by inject()

    @Parameters(index = "0", arity = "1", paramLabel = "<trace-id>", description = ["The trace ID: 1 to 32 hex digits, in either case"])
    var traceId: String = ""

    @Option(names = ["--min-duration"], description = ["Hide spans shorter than this: 1ms, 500ms (a unit is ms, s, m, h, d or w)"])
    var minDuration: String? = null

    @Option(names = ["--depth"], description = ["Cut the tree below this depth; the roots are depth 1"])
    var depth: Int? = null

    @Option(names = ["--attributes"], description = ["Print each span's attributes under its line"])
    var attributes: Boolean = false

    @Option(names = ["--no-collapse"], description = ["Print every span; do not fold siblings with the same service and operation"])
    var noCollapse: Boolean = false

    @Option(names = ["--critical-path"], description = ["Print only the spans that set the trace's end"])
    var criticalPath: Boolean = false

    @Option(names = ["--max-lines"], description = ["Most tree lines to print; 0 prints all (default: 200)"])
    var maxLines: Int = RenderOptions.DEFAULT_MAX_LINES

    @Option(names = ["--json"], description = ["Print the tracing.get.v1 JSON"])
    var json: Boolean = false

    @Mixin
    var window = TimeWindowOptions()

    override fun execute() {
        requireLocalTelemetryStack("tracing get")

        val (id, treeOptions, lookupWindow) = validated()
        val between = "between ${lookupWindow.start.describeIn(zone)} and ${lookupWindow.end.describeIn(zone)}"
        val detail =
            when (val lookup = traceQueryService.trace(id, lookupWindow).getOrElse { failWith(failureText(id, it, lookupWindow), it) }) {
                is TraceLookup.Found -> lookup.detail
                TraceLookup.OutsideWindow -> failWith("trace $id exists but has no span $between; $WIDEN")
                TraceLookup.NotFound -> failWith("trace $id not found $between; $WIDEN")
            }

        val tree = TraceTree.build(detail, treeOptions)
        println(
            if (json) {
                GetJson(id, lookupWindow, detail.partialMessage != null, detail.spans.firstNotNullOfOrNull { it.cluster }, tree, attributes)
                    .encode()
            } else {
                TreeRender(id, lookupWindow, zone, treeOptions, RenderOptions(attributes, maxLines), notes(detail)).render(tree)
            },
        )
    }

    /** One lookup's inputs, every option checked. */
    private data class Lookup(
        val id: String,
        val treeOptions: TreeOptions,
        val window: TimeWindow,
    )

    /**
     * Every option checked, in one place, before any backend work: the ID, the tree options,
     * `--max-lines` and the window. A window that starts now or later holds no trace yet; only
     * `--start` (with `--end`) can place it there, so the message names those.
     */
    private fun validated(): Lookup {
        val id = normalizedId()
        val treeOptions = treeOptions()
        if (maxLines < 0) failWith("--max-lines must not be negative, not $maxLines.")
        val lookupWindow = readingTime { window.resolve(clock, zone) }
        if (lookupWindow.startsInOrAfterSecondOf(clock.instant())) {
            failWith(
                "the window starts at ${lookupWindow.start.describeIn(zone)}, which is not in the past, so it holds no trace yet; " +
                    "set --start (and --end) to an earlier time",
            )
        }
        return Lookup(id, treeOptions, lookupWindow)
    }

    /** The ID as 32 lowercase hex digits: 1 to 32 hex digits in any case, padded on the left. */
    private fun normalizedId(): String {
        if (!HEX_ID.matches(traceId)) {
            failWith("'$traceId' is not a trace ID: use 1 to 32 hex digits (0-9, a-f; case is ignored).")
        }
        return traceId.lowercase().padStart(ID_LENGTH, '0')
    }

    private fun treeOptions(): TreeOptions {
        val min = minDuration?.let { readingTime("--min-duration: ") { TimeParser(clock, zone).parseDuration(it) } } ?: Duration.ZERO
        depth?.let { if (it < 1) failWith("--depth must be at least 1, not $it.") }
        return TreeOptions(criticalPath = criticalPath, collapse = !noCollapse, minDuration = min, depth = depth)
    }

    private fun notes(detail: TraceDetail): TraceNotes {
        val own = clusterState.clusterLabelName()
        return TraceNotes(
            otherClusters =
                detail.spans
                    .mapNotNull { it.cluster }
                    .distinct()
                    .filter { it != own }
                    .sorted(),
            partialMessage = detail.partialMessage,
        )
    }

    /** What a failed lookup prints: the backend, the trace, the window, and the status or the cause. */
    private fun failureText(
        id: String,
        failure: Throwable,
        lookupWindow: TimeWindow,
    ): String {
        val subject = "the lookup of trace $id between ${lookupWindow.start.describeIn(zone)} and ${lookupWindow.end.describeIn(zone)}"
        // One line, and the body and cause text came from the backend: escape the whole of it.
        val text =
            when (failure) {
                is TraceSearchException.TimedOut -> "${failure.backend} did not finish $subject in time. Try a shorter window."
                is TraceSearchException.BackendError ->
                    "${failure.backend} failed $subject with status ${failure.status}: ${failure.firstLine}"
                is TraceSearchException.BadResponse ->
                    "${failure.backend} answered $subject with status ${failure.status} and a body that is not a trace: ${failure.firstLine}"
                is TraceSearchException.Unreachable ->
                    "Could not reach ${failure.backend} for $subject: ${failure.cause?.message ?: failure.message}"
                else -> "Trace lookup failed for $subject: ${failure.message ?: failure::class.simpleName}"
            }
        return TerminalText.printable(text)
    }

    private companion object {
        const val ID_LENGTH = 32
        const val WIDEN = "widen the window with --since or --start"
        val HEX_ID = Regex("[0-9a-fA-F]{1,$ID_LENGTH}")
    }
}
