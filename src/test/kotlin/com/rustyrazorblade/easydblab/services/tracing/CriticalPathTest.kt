package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.services.SpanRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The backward walk that keeps only the spans setting the trace's end (design G4.1). */
class CriticalPathTest {
    private fun path(vararg spans: SpanRecord): List<String> = spanLines(CriticalPath.of(SpanTreeBuilder.build(spans.toList())))

    @Test
    fun `a slow call followed by a fast retry keeps both`() {
        val lines =
            path(
                span("root", startMs = 0, endMs = 330),
                span("slow", "root", startMs = 0, endMs = 300),
                span("retry", "root", startMs = 300, endMs = 320),
            )

        assertThat(lines).containsExactly("root", "  slow", "  retry")
    }

    @Test
    fun `of parallel children only the last-ending one is on the path`() {
        val lines =
            path(
                span("root", startMs = 0, endMs = 250),
                span("short", "root", startMs = 10, endMs = 100),
                span("longest", "root", startMs = 20, endMs = 200),
                span("middle", "root", startMs = 30, endMs = 150),
            )

        assertThat(lines).containsExactly("root", "  longest")
    }

    @Test
    fun `a tie on the end goes to the longer child`() {
        val lines =
            path(
                span("root", startMs = 0, endMs = 100),
                span("shorter", "root", startMs = 50, endMs = 100),
                span("longer", "root", startMs = 10, endMs = 100),
            )

        assertThat(lines).containsExactly("root", "  longer")
    }

    @Test
    fun `a child that a skewed clock puts before its parent's start is not on the path`() {
        val lines =
            path(
                span("root", startMs = 100, endMs = 200),
                span("skewed", "root", startMs = 10, endMs = 90),
                span("at-start", "root", startMs = 50, endMs = 100),
            )

        assertThat(lines).containsExactly("root")
    }

    @Test
    fun `the path starts at the root that ends last and walks every level`() {
        val lines =
            path(
                span("early-root", startMs = 0, endMs = 100),
                span("late-root", startMs = 10, endMs = 200),
                span("call", "late-root", startMs = 20, endMs = 190),
                span("noise", "late-root", startMs = 30, endMs = 40),
                span("inner", "call", startMs = 100, endMs = 180),
            )

        assertThat(lines).containsExactly("late-root", "  call", "    inner")
    }
}
