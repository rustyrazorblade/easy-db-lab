package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.services.SpanRecord
import java.time.Duration

/**
 * Builds a trace's span tree from its spans in the backend's order (design G2).
 *
 * - A duplicate span ID keeps the first span.
 * - Children hang under their parent in start order.
 * - A span whose parent is not in the trace is a root marked [SpanNode.parentMissing]; so is a span
 *   that names itself as its parent.
 * - A parent chain that loops is cut at the span where the chain repeats, which becomes a marked
 *   root, so a bad trace still shows every span once and cannot hang the walk.
 * - Roots are in start order.
 */
internal object SpanTreeBuilder {
    /**
     * The roots of the tree over [spans].
     *
     * @throws IllegalArgumentException when [spans] is empty.
     */
    fun build(spans: List<SpanRecord>): List<SpanNode> {
        require(spans.isNotEmpty()) { "a trace has at least one span" }
        val links = Links.of(spans)
        val traceStart = links.byId.values.minOf { it.start }
        return SpanTreeWalk.rebuild(links.roots(), links::childrenOf) { record, children: List<SpanNode> ->
            SpanNode(
                record = record,
                startOffset = Duration.between(traceStart, record.start),
                self = selfTime(record, children.map { it.record }),
                parentMissing = record.spanId in links.markedRoots,
                children = children,
            )
        }
    }

    /**
     * The span's duration less the union of its children's intervals, each clipped to the span.
     * The union, not the sum, so parallel children are not counted twice. [children] are in start
     * order.
     */
    private fun selfTime(
        span: SpanRecord,
        children: List<SpanRecord>,
    ): Duration {
        var covered = Duration.ZERO
        var reach = span.start
        children.forEach { child ->
            val from = maxOf(child.start, reach)
            val to = minOf(child.end, span.end)
            if (to > from) covered += Duration.between(from, to)
            reach = maxOf(reach, to)
        }
        return nonNegative(Duration.between(span.start, span.end) - covered)
    }

    /** The parent links of one trace, with the roots and the loop cuts worked out. */
    private class Links(
        val byId: Map<String, SpanRecord>,
    ) {
        private val children: Map<String, List<SpanRecord>> =
            byId.values
                .mapNotNull { record -> linkedParent(record)?.let { parent -> parent to record } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, siblings) -> siblings.sortedBy { it.start } }

        private val trueRoots: List<SpanRecord> = byId.values.filter { linkedParent(it) == null }

        private val cutRoots: Set<String> = loopCuts()

        /** The span IDs of every root marked parent-missing: an orphan, a self-parent or a loop cut. */
        val markedRoots: Set<String> =
            trueRoots.filter { it.parentSpanId != null }.map { it.spanId }.toSet() + cutRoots

        fun roots(): List<SpanRecord> = (trueRoots + cutRoots.map { byId.getValue(it) }).sortedBy { it.start }

        fun childrenOf(record: SpanRecord): List<SpanRecord> {
            val linked = children[record.spanId].orEmpty()
            return if (cutRoots.isEmpty()) linked else linked.filter { it.spanId !in cutRoots }
        }

        /** The parent's span ID when that parent is another span of this trace, else null. */
        private fun linkedParent(record: SpanRecord): String? = record.parentSpanId?.takeIf { it != record.spanId && it in byId }

        /**
         * Every span a walk from the true roots cannot reach sits in, or under, a parent loop. From
         * each such span, follow the parents until one repeats, cut that span from its parent, and
         * walk from it; everything that walk reaches is placed. Each span is followed or walked a
         * bounded number of times, so this is linear in the trace.
         */
        private fun loopCuts(): Set<String> {
            val placed = HashSet<String>()
            val walkFrom = { roots: List<SpanRecord> ->
                SpanTreeWalk.walk(roots, { children[it.spanId].orEmpty() }, Placer(placed))
            }
            walkFrom(trueRoots)
            val cuts = LinkedHashSet<String>()
            // Lazy, so a span an earlier cut's walk placed is skipped.
            byId.values.asSequence().filter { it.spanId !in placed }.forEach { stray ->
                val repeat = firstRepeat(stray)
                cuts.add(repeat.spanId)
                walkFrom(listOf(repeat))
            }
            return cuts
        }

        /** Follows the parents of [start] until one repeats, and returns that span. */
        private fun firstRepeat(start: SpanRecord): SpanRecord {
            val chain = HashSet<String>()
            var current = start
            while (chain.add(current.spanId)) {
                current = byId.getValue(checkNotNull(linkedParent(current)) { "an unplaced span has a parent" })
            }
            return current
        }

        companion object {
            fun of(spans: List<SpanRecord>): Links {
                val byId = LinkedHashMap<String, SpanRecord>()
                spans.forEach { byId.putIfAbsent(it.spanId, it) }
                return Links(byId)
            }
        }
    }

    /** Marks each span it reaches as placed, and stops at one already placed. */
    private class Placer(
        private val placed: MutableSet<String>,
    ) : SpanTreeWalk.Visitor<SpanRecord> {
        override fun enter(
            node: SpanRecord,
            depth: Int,
        ): Boolean = placed.add(node.spanId)
    }
}
