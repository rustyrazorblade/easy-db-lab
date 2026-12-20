package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.services.SpanRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

/** The fold of sibling spans with the same service and operation (design G3). */
class SpanTreeFolderTest {
    private fun fanOut(
        reads: Int,
        childrenEach: Int = 0,
    ): List<SpanRecord> =
        listOf(span("root", startMs = 0, endMs = 10_000)) +
            (1..reads).flatMap { n ->
                val read = span("r$n", "root", startMs = n.toLong(), endMs = 2L * n, service = "cassandra", operation = "read")
                val storage =
                    (1..childrenEach).map { c -> span("r$n-$c", "r$n", startMs = n.toLong(), operation = "storage") }
                listOf(read) + storage
            }

    @Test
    fun `240 siblings fold to one line with the nearest-rank p50 and the max`() {
        val folded = SpanTreeFolder.fold(SpanTreeBuilder.build(fanOut(240)))

        assertThat(treeLines(folded)).containsExactly("root", "  ×240 read")
        val group = folded.single().children.single() as TreeNode.Group
        assertThat(group.p50).isEqualTo(Duration.ofMillis(120))
        assertThat(group.max).isEqualTo(Duration.ofMillis(240))
    }

    @Test
    fun `a group's children merge and fold again`() {
        val folded = SpanTreeFolder.fold(SpanTreeBuilder.build(fanOut(240, childrenEach = 2)))

        assertThat(treeLines(folded)).containsExactly("root", "  ×240 read", "    ×480 storage")
    }

    @Test
    fun `a single span is not folded`() {
        val folded = SpanTreeFolder.fold(SpanTreeBuilder.build(listOf(span("root"), span("only", "root"))))

        assertThat(folded.single().children.single()).isInstanceOf(TreeNode.Span::class.java)
    }

    @Test
    fun `an orphan root and a true root with the same service and operation do not fold together`() {
        val roots =
            SpanTreeBuilder.build(
                listOf(
                    span("true-root", startMs = 0, operation = "handle"),
                    span("orphan", parent = "gone", startMs = 1, operation = "handle"),
                ),
            )

        val folded = SpanTreeFolder.fold(roots)

        assertThat(treeLines(folded)).containsExactly("handle", "handle")
        assertThat(folded.map { it.parentMissing }).containsExactly(false, true)
    }

    @Test
    fun `groups and spans keep the order of their first start`() {
        val roots =
            SpanTreeBuilder.build(
                listOf(
                    span("root", startMs = 0, endMs = 100),
                    span("a1", "root", startMs = 1, operation = "a"),
                    span("b", "root", startMs = 2, operation = "b"),
                    span("a2", "root", startMs = 3, operation = "a"),
                ),
            )

        assertThat(treeLines(SpanTreeFolder.fold(roots))).containsExactly("root", "  ×2 a", "  b")
    }

    @Test
    fun `a group sums self time and error counts and lists its hosts`() {
        val roots =
            SpanTreeBuilder.build(
                listOf(
                    span("root", startMs = 0, endMs = 100),
                    span("w1", "root", startMs = 0, endMs = 10, operation = "write", error = true, host = "app1"),
                    span("w2", "root", startMs = 10, endMs = 30, operation = "write", error = true, host = "app0"),
                    span("w3", "root", startMs = 30, endMs = 60, operation = "write", host = "app1"),
                    span("w1-child", "w1", startMs = 0, endMs = 4),
                ),
            )

        val group =
            SpanTreeFolder
                .fold(roots)
                .single()
                .children
                .single() as TreeNode.Group

        assertThat(group.errorCount).isEqualTo(2)
        assertThat(group.hosts).containsExactly("app0", "app1")
        assertThat(group.self).isEqualTo(Duration.ofMillis(56))
    }
}
