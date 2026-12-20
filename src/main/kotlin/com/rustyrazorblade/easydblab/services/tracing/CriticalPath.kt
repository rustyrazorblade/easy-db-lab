package com.rustyrazorblade.easydblab.services.tracing

/**
 * The critical path of a span tree: the chain of spans that sets the trace's end (design G4.1, the
 * backward walk Jaeger uses).
 *
 * It starts at the root that ends last. Under each span on the path it takes the child that ends
 * last, then the child that ends last at or before that child's start, and so on back to the span's
 * start; a tie on the end goes to the longer child. A child that ends at or before its parent
 * starts (clock skew) lies outside the parent and is never on the path, as in Jaeger. Each child
 * taken is walked the same way. A slow call followed by a fast retry therefore keeps both.
 *
 * Each parent's children are sorted by end once and the walk moves back through that list in one
 * pass, so a parent with k children costs O(k log k).
 */
internal object CriticalPath {
    private val lastEndingFirst: Comparator<SpanNode> =
        compareByDescending<SpanNode> { it.record.end }.thenByDescending { it.duration }

    /** The path over [roots] as a tree: one root, each span with only its children on the path. */
    fun of(roots: List<SpanNode>): List<SpanNode> {
        val last = roots.minWithOrNull(lastEndingFirst) ?: return emptyList()
        return SpanTreeWalk.rebuild(listOf(last), ::childrenOnPath) { span, children: List<SpanNode> ->
            span.withChildren(children)
        }
    }

    /** The children of [parent] on the path, in start order. */
    private fun childrenOnPath(parent: SpanNode): List<SpanNode> {
        val taken = ArrayList<SpanNode>()
        var cursor = parent.record.end
        val insideParent = parent.children.filter { it.record.end > parent.record.start }
        for (child in insideParent.sortedWith(lastEndingFirst)) {
            if (taken.isNotEmpty() && cursor <= parent.record.start) break
            if (taken.isEmpty() || child.record.end <= cursor) {
                taken.add(child)
                cursor = child.record.start
            }
        }
        return taken.asReversed()
    }
}
