package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.services.SpanRecord
import com.rustyrazorblade.easydblab.services.TraceDetail
import java.time.Instant

/** The start of every fixture trace. */
internal val TRACE_START: Instant = Instant.parse("2026-12-01T00:00:00Z")

/** A span of a fixture trace, timed in milliseconds after [TRACE_START]. */
internal fun span(
    id: String,
    parent: String? = null,
    startMs: Long = 0,
    endMs: Long = startMs + 1,
    service: String = "svc",
    operation: String = id,
    error: Boolean = false,
    host: String? = null,
): SpanRecord =
    SpanRecord(
        spanId = id,
        parentSpanId = parent,
        service = service,
        operation = operation,
        start = TRACE_START.plusMillis(startMs),
        end = TRACE_START.plusMillis(endMs),
        error = error,
        host = host,
        cluster = null,
        attributes = emptyMap(),
    )

/** A fixture trace of [spans]. */
internal fun trace(vararg spans: SpanRecord): TraceDetail = TraceDetail(traceId = "0".repeat(32), spans = spans.toList())

/** The span tree as one line a span, its ID indented two spaces a level. */
internal fun spanLines(roots: List<SpanNode>): List<String> = outline(roots, SpanNode::children) { it.record.spanId }

/** The folded tree as one line a node: `×<count> <operation>` for a group, the operation for a span. */
internal fun treeLines(roots: List<TreeNode>): List<String> =
    outline(roots, TreeNode::children) { node ->
        when (node) {
            is TreeNode.Span -> node.operation
            is TreeNode.Group -> "×${node.count} ${node.operation}"
        }
    }

private fun <T> outline(
    roots: List<T>,
    children: (T) -> List<T>,
    label: (T) -> String,
): List<String> {
    val lines = mutableListOf<String>()
    SpanTreeWalk.walk(
        roots,
        children,
        object : SpanTreeWalk.Visitor<T> {
            override fun enter(
                node: T,
                depth: Int,
            ): Boolean {
                lines.add("  ".repeat(depth - 1) + label(node))
                return true
            }
        },
    )
    return lines
}
