package com.rustyrazorblade.easydblab.services.tracing

/**
 * The one depth-first walk every step of the span tree uses: the builder, the fold, the trims, the
 * critical path and the renderer.
 *
 * It keeps its place on an explicit stack in the heap, never on the thread's call stack, so a trace
 * whose spans nest 10,000 deep cannot overflow the thread. It works on any node type: the caller
 * says how to find a node's children.
 */
internal object SpanTreeWalk {
    /**
     * What a walk does at each node. [enter] runs before the node's children (pre-order) and returns
     * false to skip the node and its whole subtree, in which case [exit] does not run for it. [exit]
     * runs after the node's last child (post-order). [depth] is 1 for a root.
     */
    interface Visitor<T> {
        /** Visits [node] before its children; returns false to skip it and its subtree. */
        fun enter(
            node: T,
            depth: Int,
        ): Boolean = true

        /** Visits [node] after its children. */
        fun exit(
            node: T,
            depth: Int,
        ) {}
    }

    /** Visits every node under [roots], depth first, roots and children in list order. */
    fun <T> walk(
        roots: List<T>,
        children: (T) -> List<T>,
        visitor: Visitor<T>,
    ) {
        val stack = ArrayDeque<Frame<T>>()
        roots.forEach { root ->
            push(stack, root, 1, children, visitor)
            drain(stack, children, visitor)
        }
    }

    /**
     * Rebuilds the forest under [roots] from the leaves up: [transform] receives each node with its
     * already rebuilt children. A node that [keep] rejects is left out with its subtree.
     */
    fun <T, R> rebuild(
        roots: List<T>,
        children: (T) -> List<T>,
        keep: (T, Int) -> Boolean = { _, _ -> true },
        transform: (T, List<R>) -> R,
    ): List<R> {
        val built = ArrayDeque<MutableList<R>>()
        built.addLast(mutableListOf())
        walk(
            roots,
            children,
            object : Visitor<T> {
                override fun enter(
                    node: T,
                    depth: Int,
                ): Boolean = keep(node, depth).also { kept -> if (kept) built.addLast(mutableListOf()) }

                override fun exit(
                    node: T,
                    depth: Int,
                ) {
                    val rebuiltChildren = built.removeLast()
                    built.last().add(transform(node, rebuiltChildren))
                }
            },
        )
        return built.single()
    }

    /** The sum of [weight] over every node under [roots]. */
    fun <T> sum(
        roots: List<T>,
        children: (T) -> List<T>,
        weight: (T) -> Int,
    ): Int {
        var total = 0
        walk(
            roots,
            children,
            object : Visitor<T> {
                override fun enter(
                    node: T,
                    depth: Int,
                ): Boolean {
                    total += weight(node)
                    return true
                }
            },
        )
        return total
    }

    private fun <T> drain(
        stack: ArrayDeque<Frame<T>>,
        children: (T) -> List<T>,
        visitor: Visitor<T>,
    ) {
        while (stack.isNotEmpty()) {
            val top = stack.last()
            if (top.children.hasNext()) {
                push(stack, top.children.next(), top.depth + 1, children, visitor)
            } else {
                stack.removeLast()
                visitor.exit(top.node, top.depth)
            }
        }
    }

    private fun <T> push(
        stack: ArrayDeque<Frame<T>>,
        node: T,
        depth: Int,
        children: (T) -> List<T>,
        visitor: Visitor<T>,
    ) {
        if (visitor.enter(node, depth)) stack.addLast(Frame(node, depth, children(node).iterator()))
    }

    /** One node on the walk's stack, with its place among its children. */
    private class Frame<T>(
        val node: T,
        val depth: Int,
        val children: Iterator<T>,
    )
}
