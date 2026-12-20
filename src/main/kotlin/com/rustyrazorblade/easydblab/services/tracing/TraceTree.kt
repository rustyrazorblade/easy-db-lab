package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.services.TraceDetail
import java.time.Duration
import java.time.Instant

/**
 * The tree `tracing get` prints for one trace, built, folded and trimmed, with the totals the
 * header needs and the counts the footer needs. The renderer only formats it.
 *
 * @property roots the root lines, in start order.
 * @property totals the whole trace's totals, before any trim.
 * @property hidden the spans the trims removed.
 */
class TraceTree(
    val roots: List<TreeNode>,
    val totals: TraceTotals,
    val hidden: HiddenSpans,
) {
    companion object {
        /**
         * Builds the tree of [detail] and applies [options] in design G4's order: the critical path,
         * then the fold, then `--min-duration`, then `--depth`. The critical path turns the fold off.
         *
         * @throws IllegalArgumentException when [detail] holds no span.
         */
        fun build(
            detail: TraceDetail,
            options: TreeOptions = TreeOptions(),
        ): TraceTree {
            val built = SpanTreeBuilder.build(detail.spans)
            val path = if (options.criticalPath) CriticalPath.of(built) else built
            val lines =
                if (options.collapse && !options.criticalPath) SpanTreeFolder.fold(path) else SpanTreeFolder.unfolded(path)
            val long = TreeTrim.hideShorterThan(lines, options.minDuration)
            val shallow = options.depth?.let { TreeTrim.cutBelow(long.roots, it) } ?: TreeTrim.Trimmed(long.roots, 0)
            return TraceTree(
                roots = shallow.roots,
                totals = TraceTotals.of(built),
                hidden = HiddenSpans(belowMinDuration = long.removed, belowDepth = shallow.removed),
            )
        }
    }
}

/**
 * How `tracing get` shapes the tree.
 *
 * @property criticalPath keep only the critical path (`--critical-path`); the fold does not apply.
 * @property collapse fold siblings with the same service and operation (off with `--no-collapse`).
 * @property minDuration hide lines shorter than this (`--min-duration`); zero hides nothing.
 * @property depth cut below this depth, the roots being 1 (`--depth`), or null for no cut.
 * @throws IllegalArgumentException when [minDuration] is negative or [depth] is under 1.
 */
data class TreeOptions(
    val criticalPath: Boolean = false,
    val collapse: Boolean = true,
    val minDuration: Duration = Duration.ZERO,
    val depth: Int? = null,
) {
    init {
        require(!minDuration.isNegative) { "minDuration must not be negative: $minDuration" }
        require(depth == null || depth >= 1) { "depth must be at least 1: $depth" }
    }
}

/**
 * The spans the trims removed, for the footer.
 *
 * @property belowMinDuration hidden by `--min-duration`.
 * @property belowDepth cut by `--depth`, among those `--min-duration` left.
 */
data class HiddenSpans(
    val belowMinDuration: Int,
    val belowDepth: Int,
)

/**
 * The whole trace's totals for the header, counted after duplicate span IDs are dropped.
 *
 * @property start the first span's start.
 * @property duration the last end less the first start.
 * @property spanCount the number of distinct spans.
 * @property serviceCount the number of distinct services.
 */
data class TraceTotals(
    val start: Instant,
    val duration: Duration,
    val spanCount: Int,
    val serviceCount: Int,
) {
    companion object {
        /** The totals of the tree under [roots], which holds every span of the trace once. */
        fun of(roots: List<SpanNode>): TraceTotals {
            var spanCount = 0
            val services = HashSet<String>()
            var start = Instant.MAX
            var end = Instant.MIN
            SpanTreeWalk.walk(
                roots,
                SpanNode::children,
                object : SpanTreeWalk.Visitor<SpanNode> {
                    override fun enter(
                        node: SpanNode,
                        depth: Int,
                    ): Boolean {
                        spanCount++
                        services.add(node.record.service)
                        start = minOf(start, node.record.start)
                        end = maxOf(end, node.record.end)
                        return true
                    }
                },
            )
            return TraceTotals(start, nonNegative(Duration.between(start, end)), spanCount, services.size)
        }
    }
}
