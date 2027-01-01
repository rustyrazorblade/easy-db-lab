package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.commands.readout.TerminalText.printable
import com.rustyrazorblade.easydblab.commands.readout.TimeOfDayText
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.tracing.SpanTreeWalk
import com.rustyrazorblade.easydblab.services.tracing.TraceTree
import com.rustyrazorblade.easydblab.services.tracing.TreeNode
import com.rustyrazorblade.easydblab.services.tracing.TreeOptions
import java.time.ZoneId

/**
 * What `tracing get` prints besides the tree.
 *
 * @property attributes print each span's attributes under its line (`--attributes`).
 * @property maxLines the most tree lines to print; 0 prints all (`--max-lines`).
 * @throws IllegalArgumentException when [maxLines] is negative.
 */
data class RenderOptions(
    val attributes: Boolean = false,
    val maxLines: Int = DEFAULT_MAX_LINES,
) {
    init {
        require(maxLines >= 0) { "maxLines must not be negative: $maxLines" }
    }

    /** The default for `--max-lines`. */
    companion object {
        /** Lines printed when `--max-lines` is not given. */
        const val DEFAULT_MAX_LINES = 200
    }
}

/**
 * The notes the header carries after the totals.
 *
 * @property otherClusters the clusters, other than this one, that the trace's spans came from.
 * @property partialMessage Tempo's message when it could not combine the whole trace, else null.
 */
data class TraceNotes(
    val otherClusters: List<String> = emptyList(),
    val partialMessage: String? = null,
)

/**
 * The text `tracing get` prints (design G5): a header with the trace's totals, then one line a
 * node, indented two spaces a level, then one footer line for each cut that hid something and for
 * the line cap. It formats a [TraceTree] and decides nothing about its shape.
 *
 * The tree is walked with [SpanTreeWalk], never recursion, so a 10,000-deep chain prints. Only
 * the lines that will print are built, so a 100,000-line tree capped at 200 builds 200 strings.
 * Every string that came from a span passes through [TerminalText.printable].
 *
 * @property traceId the 32-digit ID the header names.
 * @property window the window the lookup read, for the start time's date.
 * @property zone the zone times print in.
 * @property treeOptions the trims the tree was built with, for the footer.
 * @property options what else to print.
 * @property notes the header notes.
 */
class TreeRender(
    private val traceId: String,
    private val window: TimeWindow,
    private val zone: ZoneId,
    private val treeOptions: TreeOptions,
    private val options: RenderOptions,
    private val notes: TraceNotes = TraceNotes(),
) {
    /** The report of [tree], as one string. */
    fun render(tree: TraceTree): String {
        val body = body(tree)
        val footers =
            listOfNotNull(
                hiddenFooter(tree.hidden.belowMinDuration),
                depthFooter(tree.hidden.belowDepth),
                capFooter(body),
            )
        val sections = header(tree) + body.printed + if (footers.isEmpty()) emptyList() else listOf("") + footers
        return sections.joinToString("\n")
    }

    private fun header(tree: TraceTree): List<String> {
        val totals = tree.totals
        val times = TimeOfDayText(window, zone, listOf(totals.start))
        val line =
            "trace $traceId  start ${times.format(totals.start)}  duration ${DurationText.format(totals.duration)}" +
                "  spans ${totals.spanCount}  services ${totals.serviceCount}"
        val clusterNote = notes.otherClusters.takeIf { it.isNotEmpty() }?.let { "(from cluster ${printable(it.joinToString(", "))})" }
        val partialNote = notes.partialMessage?.let { "(partial trace${if (it.isBlank()) "" else ": ${printable(it)}"})" }
        return listOfNotNull(line, clusterNote, partialNote)
    }

    /** The tree's lines, keeping the first [RenderOptions.maxLines] and counting all. */
    private fun body(tree: TraceTree): Body {
        val printed = mutableListOf<String>()
        var total = 0
        val limit = if (options.maxLines == 0) Int.MAX_VALUE else options.maxLines

        // Build a line only when it is kept: past the cap only the count grows, so a 10,000-deep
        // chain does not build its ~100M characters of indent just to drop them.
        fun add(line: () -> String) {
            total++
            if (printed.size < limit) printed.add(line())
        }
        SpanTreeWalk.walk(
            tree.roots,
            TreeNode::children,
            object : SpanTreeWalk.Visitor<TreeNode> {
                override fun enter(
                    node: TreeNode,
                    depth: Int,
                ): Boolean {
                    add { INDENT.repeat(depth - 1) + line(node) }
                    if (options.attributes && node is TreeNode.Span) {
                        node.attributes.toSortedMap().forEach { (key, value) ->
                            add { INDENT.repeat(depth - 1) + ATTRIBUTE_INDENT + printable(key) + "=" + printable(value) }
                        }
                    }
                    return true
                }
            },
        )
        return Body(printed, total)
    }

    private fun line(node: TreeNode): String =
        when (node) {
            is TreeNode.Span ->
                listOf(
                    label(node),
                    DurationText.format(node.duration),
                    "self ${DurationText.format(node.self)}",
                    hosts(node),
                ).joinToString("  ") + (if (node.errorCount > 0) "  $ERROR_MARK" else "")
            is TreeNode.Group ->
                listOf(
                    "$TIMES${node.count} ${label(node)}",
                    "p50 ${DurationText.format(node.p50)}",
                    "max ${DurationText.format(node.max)}",
                    "self ${DurationText.format(node.self)}",
                    hosts(node),
                ).joinToString("  ") +
                    (if (node.errorCount > 0) "  $ERROR_MARK${node.errorCount}" else "") +
                    (if (options.attributes) "  $FOLD_OFF" else "")
        }

    private fun label(node: TreeNode): String =
        printable("${node.service} ${node.operation}") + if (node.parentMissing) " $PARENT_MISSING" else ""

    /** `app0`, `app0+2` for a group over three hosts, or `-` when no span names a host. */
    private fun hosts(node: TreeNode): String {
        val first = node.hosts.firstOrNull() ?: return NO_HOST
        val others = node.hosts.size - 1
        return printable(first) + if (others > 0) "+$others" else ""
    }

    private fun hiddenFooter(count: Int): String? =
        count.takeIf { it > 0 }?.let { "hid $it ${spans(it)} under ${DurationText.format(treeOptions.minDuration)} (--min-duration)" }

    private fun depthFooter(count: Int): String? =
        count.takeIf { it > 0 }?.let { "cut $it ${spans(it)} below depth ${treeOptions.depth} (--depth)" }

    private fun capFooter(body: Body): String? =
        body.total.takeIf { it > body.printed.size }?.let { "printed ${body.printed.size} of $it lines (--max-lines 0 prints all)" }

    private fun spans(count: Int): String = if (count == 1) "span" else "spans"

    /** The tree's printed lines, and how many it has in all. */
    private class Body(
        val printed: List<String>,
        val total: Int,
    )

    private companion object {
        const val INDENT = "  "
        const val ATTRIBUTE_INDENT = "    "
        const val ERROR_MARK = "!"
        const val TIMES = "×"
        const val NO_HOST = "-"
        const val PARENT_MISSING = "(parent not in trace)"
        const val FOLD_OFF = "(fold off: --no-collapse)"
    }
}
