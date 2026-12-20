package com.rustyrazorblade.easydblab.services.tracing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

/** The span tree from a trace's spans (design G2): roots, order, self time, duplicates and loops. */
class SpanTreeBuilderTest {
    @Test
    fun `a span whose parent is not in the trace is a marked root`() {
        val roots = SpanTreeBuilder.build(listOf(span("a"), span("b", parent = "gone", startMs = 5)))

        assertThat(roots.map { it.record.spanId to it.parentMissing }).containsExactly("a" to false, "b" to true)
    }

    @Test
    fun `roots and children are in start order`() {
        val roots =
            SpanTreeBuilder.build(
                listOf(
                    span("late-root", startMs = 50, endMs = 60),
                    span("root", startMs = 0, endMs = 40),
                    span("second", parent = "root", startMs = 20),
                    span("first", parent = "root", startMs = 10),
                ),
            )

        assertThat(spanLines(roots)).containsExactly("root", "  first", "  second", "late-root")
    }

    @Test
    fun `the start offset is measured from the trace's first start`() {
        val roots = SpanTreeBuilder.build(listOf(span("root", startMs = 100, endMs = 200), span("c", "root", 130, 140)))

        assertThat(
            roots
                .single()
                .children
                .single()
                .startOffset,
        ).isEqualTo(Duration.ofMillis(30))
    }

    @Test
    fun `self time takes the union of overlapping children, not their sum`() {
        val roots =
            SpanTreeBuilder.build(
                listOf(
                    span("root", startMs = 0, endMs = 100),
                    span("a", parent = "root", startMs = 10, endMs = 50),
                    span("b", parent = "root", startMs = 30, endMs = 70),
                ),
            )

        assertThat(roots.single().self).isEqualTo(Duration.ofMillis(40))
    }

    @Test
    fun `a child that runs past its parent is clipped to the parent`() {
        val roots =
            SpanTreeBuilder.build(
                listOf(span("root", startMs = 0, endMs = 100), span("late", parent = "root", startMs = 80, endMs = 150)),
            )

        assertThat(roots.single().self).isEqualTo(Duration.ofMillis(80))
    }

    @Test
    fun `a duplicate span ID keeps the first span`() {
        val roots =
            SpanTreeBuilder.build(
                listOf(span("a", operation = "first"), span("a", operation = "second"), span("b", "a")),
            )

        assertThat(roots.map { it.record.operation }).containsExactly("first")
        assertThat(spanLines(roots)).containsExactly("a", "  b")
    }

    @Test
    fun `a parent loop is cut at the repeat and every span appears once`() {
        val roots =
            SpanTreeBuilder.build(
                listOf(
                    span("a", parent = "b", startMs = 0),
                    span("b", parent = "a", startMs = 1),
                    span("c", parent = "a", startMs = 2),
                    span("self", parent = "self", startMs = 3),
                ),
            )

        assertThat(spanLines(roots)).containsExactly("a", "  b", "  c", "self")
        assertThat(roots.map { it.parentMissing }).containsExactly(true, true)
    }
}
