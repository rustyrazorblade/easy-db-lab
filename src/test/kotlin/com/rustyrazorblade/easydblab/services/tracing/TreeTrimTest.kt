package com.rustyrazorblade.easydblab.services.tracing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

/** `--min-duration` and `--depth`, and the order [TraceTree.build] applies the steps in (design G4). */
class TreeTrimTest {
    private val detail =
        trace(
            span("root", startMs = 0, endMs = 100),
            span("long", "root", startMs = 0, endMs = 50),
            span("long-a", "long", startMs = 0, endMs = 20),
            span("long-b", "long", startMs = 20, endMs = 40),
            span("short", "root", startMs = 60, endMs = 61),
            span("short-child", "short", startMs = 60, endMs = 61),
        )

    @Test
    fun `min-duration hides short subtrees and counts their spans`() {
        val tree = TraceTree.build(detail, TreeOptions(minDuration = Duration.ofMillis(10)))

        assertThat(treeLines(tree.roots)).containsExactly("root", "  long", "    long-a", "    long-b")
        assertThat(tree.hidden).isEqualTo(HiddenSpans(belowMinDuration = 2, belowDepth = 0))
    }

    @Test
    fun `depth 2 cuts below the second level and counts the cut spans`() {
        val tree = TraceTree.build(detail, TreeOptions(depth = 2))

        assertThat(treeLines(tree.roots)).containsExactly("root", "  long", "  short")
        assertThat(tree.hidden).isEqualTo(HiddenSpans(belowMinDuration = 0, belowDepth = 3))
    }

    @Test
    fun `min-duration runs after the fold, so it compares a group's max`() {
        val fanOut =
            trace(
                span("root", startMs = 0, endMs = 100),
                *(1..5).map { span("r$it", "root", startMs = it.toLong(), endMs = it * 2L, operation = "read") }.toTypedArray(),
            )

        val tree = TraceTree.build(fanOut, TreeOptions(minDuration = Duration.ofMillis(4)))

        assertThat(treeLines(tree.roots)).containsExactly("root", "  ×5 read")
        assertThat(tree.hidden.belowMinDuration).isZero()
    }

    @Test
    fun `depth runs after min-duration, so a span counts once, under the first trim that removes it`() {
        val tree = TraceTree.build(detail, TreeOptions(minDuration = Duration.ofMillis(10), depth = 2))

        assertThat(treeLines(tree.roots)).containsExactly("root", "  long")
        assertThat(tree.hidden).isEqualTo(HiddenSpans(belowMinDuration = 2, belowDepth = 2))
    }

    @Test
    fun `the critical path runs before the trims and turns the fold off`() {
        val sequential =
            trace(
                span("root", startMs = 0, endMs = 100),
                span("call-1", "root", startMs = 0, endMs = 40, operation = "call"),
                span("call-2", "root", startMs = 40, endMs = 99, operation = "call"),
                span("parallel", "root", startMs = 1, endMs = 2),
            )

        val path = TraceTree.build(sequential, TreeOptions(criticalPath = true))
        val cut = TraceTree.build(sequential, TreeOptions(criticalPath = true, depth = 1))

        assertThat(treeLines(path.roots)).containsExactly("root", "  call", "  call")
        assertThat(cut.hidden.belowDepth).isEqualTo(2)
        assertThat(cut.totals.spanCount).isEqualTo(4)
    }
}
