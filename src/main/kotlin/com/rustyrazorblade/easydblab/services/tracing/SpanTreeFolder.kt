package com.rustyrazorblade.easydblab.services.tracing

/**
 * Folds sibling spans with the same service and operation into one [TreeNode.Group] (design G3).
 *
 * Siblings are grouped through a map keyed by service, operation and parent-missing, so a fan-out
 * of 100,000 spans folds in linear time. A group's children are its members' children merged in
 * start order and folded again by the same rule. Groups and single spans keep the order of their
 * first start. A lone span stays a [TreeNode.Span].
 */
internal object SpanTreeFolder {
    /** The folded tree over [roots]. */
    fun fold(roots: List<SpanNode>): List<TreeNode> =
        SpanTreeWalk.rebuild(siblingGroups(roots), { members -> siblingGroups(mergedChildren(members)) }) {
            members,
            children: List<TreeNode>,
            ->
            if (members.size == 1) TreeNode.Span(members.single(), children) else TreeNode.Group(members, children)
        }

    /** The tree over [roots] with every span on its own line, for `--no-collapse` and `--critical-path`. */
    fun unfolded(roots: List<SpanNode>): List<TreeNode> =
        SpanTreeWalk.rebuild(roots, SpanNode::children) { span, children: List<TreeNode> ->
            TreeNode.Span(span, children)
        }

    private fun siblingGroups(siblings: List<SpanNode>): List<List<SpanNode>> {
        val groups = LinkedHashMap<FoldKey, MutableList<SpanNode>>()
        siblings.forEach { span -> groups.getOrPut(FoldKey.of(span)) { mutableListOf() }.add(span) }
        return groups.values.toList()
    }

    private fun mergedChildren(members: List<SpanNode>): List<SpanNode> =
        members.singleOrNull()?.children ?: members.flatMap { it.children }.sortedBy { it.startOffset }

    /** What makes two siblings fold together. */
    private data class FoldKey(
        val service: String,
        val operation: String,
        val parentMissing: Boolean,
    ) {
        companion object {
            fun of(span: SpanNode): FoldKey = FoldKey(span.record.service, span.record.operation, span.parentMissing)
        }
    }
}
