package com.rustyrazorblade.easydblab.commands.tracing.json

import com.rustyrazorblade.easydblab.commands.readout.durationMs
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.tracing.SpanTreeWalk
import com.rustyrazorblade.easydblab.services.tracing.TraceTree
import com.rustyrazorblade.easydblab.services.tracing.TreeNode
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * What `tracing get --json` prints: the `tracing.get.v1` schema documented in
 * `docs/reference/commands.md`. It is our own shape, never the backend's. Every field is always
 * present (null when unknown or not meant for that node type), and a changed field is a new
 * schema version.
 *
 * The tree is written by an explicit walk, not by the serializer, because a serializer recurses
 * once per level and a trace can nest 10,000 deep. For the same reason each root is written on
 * one compact line: indenting a 10,000-deep chain would print a line of 40,000 spaces at its leaf.
 * The top-level fields are pretty-printed, one a line, so `jq` and a reader both cope.
 *
 * @property traceId the 32-digit ID.
 * @property window the window the lookup read.
 * @property partial true when Tempo could not combine the whole trace.
 * @property cluster the cluster the trace's spans name, or null when none does.
 * @property tree the folded and trimmed tree.
 * @property attributes whether span nodes carry their attributes.
 */
class GetJson(
    private val traceId: String,
    private val window: TimeWindow,
    private val partial: Boolean,
    private val cluster: String?,
    private val tree: TraceTree,
    private val attributes: Boolean,
) {
    /** This trace as the JSON the command prints. */
    fun encode(): String {
        val totals = tree.totals
        val fields =
            listOf(
                field("schema", text(Constants.Tracing.GET_JSON_SCHEMA)),
                field("traceId", text(traceId)),
                field("window", """{"start":${text(window.start.toString())},"end":${text(window.end.toString())}}"""),
                field("partial", partial.toString()),
                field("cluster", text(cluster)),
                field("start", text(totals.start.toString())),
                field("durationMs", number(durationMs(totals.duration))),
                field("spanCount", totals.spanCount.toString()),
                field("serviceCount", totals.serviceCount.toString()),
                field(
                    "hidden",
                    """{"belowMinDuration":${tree.hidden.belowMinDuration},"belowDepth":${tree.hidden.belowDepth}}""",
                ),
                field("roots", roots()),
            )
        return "{\n" + fields.joinToString(",\n") + "\n}"
    }

    private fun field(
        name: String,
        value: String,
    ): String = "  ${text(name)}: $value"

    /** The roots as an array with one compact node a line. */
    private fun roots(): String {
        val out = StringBuilder("[")
        val hasSibling = ArrayDeque<Boolean>()
        hasSibling.addLast(false)
        SpanTreeWalk.walk(
            tree.roots,
            TreeNode::children,
            object : SpanTreeWalk.Visitor<TreeNode> {
                override fun enter(
                    node: TreeNode,
                    depth: Int,
                ): Boolean {
                    if (hasSibling.removeLast()) {
                        out.append(if (depth == 1) ",\n    " else ",")
                    } else if (depth == 1) {
                        out.append("\n    ")
                    }
                    hasSibling.addLast(true)
                    out.append(nodeHead(node)).append(",\"children\":[")
                    hasSibling.addLast(false)
                    return true
                }

                override fun exit(
                    node: TreeNode,
                    depth: Int,
                ) {
                    hasSibling.removeLast()
                    out.append("]}")
                }
            },
        )
        return out.append(if (tree.roots.isEmpty()) "]" else "\n  ]").toString()
    }

    /** Every field of [node] but its children, as the start of a JSON object. */
    private fun nodeHead(node: TreeNode): String {
        val span = node as? TreeNode.Span
        val group = node as? TreeNode.Group
        val fields =
            listOf(
                "type" to text(if (group != null) "group" else "span"),
                "service" to text(node.service),
                "operation" to text(node.operation),
                "startOffsetMs" to number(durationMs(node.startOffset)),
                "durationMs" to (span?.let { number(durationMs(it.duration)) } ?: "null"),
                "count" to (group?.count?.toString() ?: "null"),
                "p50Ms" to (group?.let { number(durationMs(it.p50)) } ?: "null"),
                "maxMs" to (group?.let { number(durationMs(it.max)) } ?: "null"),
                "selfMs" to number(durationMs(node.self)),
                "hosts" to node.hosts.joinToString(",", "[", "]") { text(it) },
                "errorCount" to node.errorCount.toString(),
                "spanId" to text(span?.spanId),
                "parentMissing" to node.parentMissing.toString(),
                "attributes" to attributesOf(span),
            )
        return fields.joinToString(",", "{") { (name, value) -> "${text(name)}:$value" }
    }

    private fun attributesOf(span: TreeNode.Span?): String =
        if (!attributes || span == null) {
            "null"
        } else {
            span.attributes
                .toSortedMap()
                .entries
                .joinToString(",", "{", "}") { (key, value) -> "${text(key)}:${text(value)}" }
        }

    private fun text(value: String?): String = value?.let { JsonPrimitive(it).toString() } ?: JsonNull.toString()

    private fun number(value: Double): String = JsonPrimitive(value).toString()
}
