package com.rustyrazorblade.easydblab.services.tracing

import java.time.Duration

/**
 * One line of the tree `tracing get` prints: a single [Span], or a [Group] of sibling spans that
 * share a service and an operation. It carries every value the text and JSON output need, so the
 * renderer only formats.
 *
 * The variants are not data classes, so that no generated `equals`, `hashCode` or `toString`
 * recurses through a deep tree.
 */
sealed interface TreeNode {
    /** The service of the span, or of every member of the group. */
    val service: String

    /** The operation of the span, or of every member of the group. */
    val operation: String

    /** The (first) start, relative to the trace's first start. */
    val startOffset: Duration

    /** The span's self time, or the members' self times summed. */
    val self: Duration

    /** The distinct hosts, sorted. */
    val hosts: List<String>

    /** The number of spans in error that this line stands for. */
    val errorCount: Int

    /** True for a root whose parent is not in the trace. */
    val parentMissing: Boolean

    /** The number of spans this line stands for, not counting its children. */
    val spanCount: Int

    /** The duration, or a group's longest member: what `--min-duration` compares. */
    val longest: Duration

    /** The child lines, in the order of their first start. */
    val children: List<TreeNode>

    /** This line with [children] in place of its own. */
    fun withChildren(children: List<TreeNode>): TreeNode

    /** One span on its own line. */
    class Span(
        val span: SpanNode,
        override val children: List<TreeNode>,
    ) : TreeNode {
        override val service: String get() = span.record.service
        override val operation: String get() = span.record.operation
        override val startOffset: Duration get() = span.startOffset
        override val self: Duration get() = span.self
        override val hosts: List<String> get() = listOfNotNull(span.record.host)
        override val errorCount: Int get() = if (span.record.error) 1 else 0
        override val parentMissing: Boolean get() = span.parentMissing
        override val spanCount: Int get() = 1
        override val longest: Duration get() = span.duration

        /** The span's 16-hex-digit ID. */
        val spanId: String get() = span.record.spanId

        /** The span's duration. */
        val duration: Duration get() = span.duration

        /** The span's own attributes. */
        val attributes: Map<String, String> get() = span.record.attributes

        override fun withChildren(children: List<TreeNode>): TreeNode = Span(span, children)
    }

    /**
     * Two or more sibling spans with the same service and operation, folded into one line.
     *
     * @property members the folded spans, in start order.
     * @throws IllegalArgumentException when [members] holds fewer than two spans.
     */
    class Group(
        val members: List<SpanNode>,
        override val children: List<TreeNode>,
    ) : TreeNode {
        init {
            require(members.size >= 2) { "a group folds two or more spans, not ${members.size}" }
        }

        private val sortedDurations = members.map { it.duration }.sorted()

        override val service: String get() = members.first().record.service
        override val operation: String get() = members.first().record.operation
        override val startOffset: Duration get() = members.first().startOffset
        override val self: Duration = members.fold(Duration.ZERO) { sum, member -> sum + member.self }
        override val hosts: List<String> = members.mapNotNull { it.record.host }.distinct().sorted()
        override val errorCount: Int = members.count { it.record.error }
        override val parentMissing: Boolean get() = members.first().parentMissing
        override val spanCount: Int get() = members.size
        override val longest: Duration get() = max

        /** The number of folded spans. */
        val count: Int get() = members.size

        /** The members' median duration, by nearest rank. */
        val p50: Duration get() = sortedDurations[(sortedDurations.size + 1) / 2 - 1]

        /** The members' longest duration. */
        val max: Duration get() = sortedDurations.last()

        override fun withChildren(children: List<TreeNode>): TreeNode = Group(members, children)
    }
}
