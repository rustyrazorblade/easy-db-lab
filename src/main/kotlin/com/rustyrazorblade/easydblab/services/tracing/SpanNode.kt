package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.services.SpanRecord
import java.time.Duration

/**
 * One span placed in its trace's tree by [SpanTreeBuilder]: the span as the backend returned it,
 * where it starts relative to the trace, its self time, and its children in start order.
 *
 * Not a data class on purpose: the generated `equals`, `hashCode` and `toString` would recurse
 * through [children] and overflow the thread stack on a deep chain.
 *
 * @property record the span.
 * @property startOffset the span's start less the trace's first start.
 * @property self the span's duration less the union of its children's intervals, clipped to the span.
 * @property parentMissing true for a root whose parent is not in the trace, or whose parent link was
 *   cut because the chain looped.
 * @property children the child spans, ordered by start.
 */
class SpanNode(
    val record: SpanRecord,
    val startOffset: Duration,
    val self: Duration,
    val parentMissing: Boolean,
    val children: List<SpanNode>,
) {
    /** The span's end less its start, zero when a bad clock puts the end first. */
    val duration: Duration = nonNegative(Duration.between(record.start, record.end))

    /** This span with [children] in place of its own. */
    fun withChildren(children: List<SpanNode>): SpanNode = SpanNode(record, startOffset, self, parentMissing, children)
}

/** [duration], or zero when it is negative. */
internal fun nonNegative(duration: Duration): Duration = if (duration.isNegative) Duration.ZERO else duration
