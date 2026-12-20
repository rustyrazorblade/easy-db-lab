package com.rustyrazorblade.easydblab.services.tracing

import java.time.Duration

/**
 * The two trims of a folded tree (design G4 steps 3 and 4): `--min-duration` and `--depth`. Each
 * removes whole subtrees and counts the spans it removed, a group counting as all of its members.
 */
internal object TreeTrim {
    /** Hides every line whose [TreeNode.longest] is under [minDuration], with its subtree. */
    fun hideShorterThan(
        roots: List<TreeNode>,
        minDuration: Duration,
    ): Trimmed = trim(roots) { node, _ -> node.longest >= minDuration }

    /** Cuts every line below [depth], the roots being depth 1. */
    fun cutBelow(
        roots: List<TreeNode>,
        depth: Int,
    ): Trimmed = trim(roots) { _, nodeDepth -> nodeDepth <= depth }

    private fun trim(
        roots: List<TreeNode>,
        keep: (TreeNode, Int) -> Boolean,
    ): Trimmed {
        var removed = 0
        val kept =
            SpanTreeWalk.rebuild(
                roots,
                TreeNode::children,
                keep = { node, depth ->
                    keep(node, depth).also { kept -> if (!kept) removed += spansUnder(node) }
                },
            ) { node, children: List<TreeNode> -> node.withChildren(children) }
        return Trimmed(kept, removed)
    }

    private fun spansUnder(node: TreeNode): Int = SpanTreeWalk.sum(listOf(node), TreeNode::children) { it.spanCount }

    /**
     * A trimmed tree.
     *
     * @property roots what is left.
     * @property removed the number of spans removed.
     */
    class Trimmed(
        val roots: List<TreeNode>,
        val removed: Int,
    )
}
