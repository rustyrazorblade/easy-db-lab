package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.TraceDetail
import com.rustyrazorblade.easydblab.services.tracing.TRACE_START
import com.rustyrazorblade.easydblab.services.tracing.TraceTree
import com.rustyrazorblade.easydblab.services.tracing.TreeOptions
import com.rustyrazorblade.easydblab.services.tracing.span
import com.rustyrazorblade.easydblab.services.tracing.trace
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.ZoneOffset

/** What `tracing get` prints for a tree: the header, the span and group lines, the notes and each footer. */
class TreeRenderTest {
    private val window = TimeWindow(TRACE_START, TRACE_START.plusSeconds(3600))
    private val id = "0".repeat(32)

    /** A 100 ms root over three `cass read` calls of 10, 20 and 5 ms, one of them an error, on two hosts. */
    private val request =
        trace(
            span("root", startMs = 0, endMs = 100, service = "api", operation = "handle", host = "app0"),
            span("r1", "root", startMs = 10, endMs = 20, service = "cass", operation = "read", host = "db0"),
            span("r2", "root", startMs = 30, endMs = 50, service = "cass", operation = "read", host = "db1", error = true),
            span("r3", "root", startMs = 60, endMs = 65, service = "cass", operation = "read", host = "db0"),
        )

    private fun render(
        detail: TraceDetail,
        treeOptions: TreeOptions = TreeOptions(),
        options: RenderOptions = RenderOptions(),
        notes: TraceNotes = TraceNotes(),
    ): List<String> =
        TreeRender(id, window, ZoneOffset.UTC, treeOptions, options, notes)
            .render(TraceTree.build(detail, treeOptions))
            .lines()

    @Test
    fun `the header holds the totals and each line holds its durations, host and error mark`() {
        assertThat(render(request)).containsExactly(
            "trace $id  start 00:00:00  duration 100.0ms  spans 4  services 2",
            "api handle  100.0ms  self 65.0ms  app0",
            "  ×3 cass read  p50 10.0ms  max 20.0ms  self 35.0ms  db0+1  !1",
        )
    }

    @Test
    fun `an unfolded error span ends in a bang and a span with no host shows a dash`() {
        val lines = render(request, TreeOptions(collapse = false))

        assertThat(lines).contains(
            "  cass read  20.0ms  self 20.0ms  db1  !",
            "api handle  100.0ms  self 65.0ms  app0",
        )
        assertThat(render(trace(span("a", host = null)))).contains("svc a  1.0ms  self 1.0ms  -")
    }

    @Test
    fun `a root whose parent is missing says so`() {
        val lines = render(trace(span("a", parent = "gone", host = "app0")))

        assertThat(lines[1]).isEqualTo("svc a (parent not in trace)  1.0ms  self 1.0ms  app0")
    }

    @Test
    fun `attributes print sorted under their span, and a group says its fold is off`() {
        val detail =
            trace(
                span("root", startMs = 0, endMs = 10).copy(attributes = mapOf("b" to "2", "a" to "1")),
                span("x", "root", startMs = 1, endMs = 2, operation = "read"),
                span("y", "root", startMs = 3, endMs = 4, operation = "read"),
            )

        val lines = render(detail, options = RenderOptions(attributes = true))

        assertThat(lines.drop(1)).containsExactly(
            "svc root  10.0ms  self 8.0ms  -",
            "    a=1",
            "    b=2",
            "  ×2 svc read  p50 1.0ms  max 1.0ms  self 2.0ms  -  (fold off: --no-collapse)",
        )
    }

    @Test
    fun `the header names another cluster and Tempo's message for a partial trace`() {
        val lines = render(request, notes = TraceNotes(listOf("other-c9"), "failed to combine"))

        assertThat(lines.subList(0, 3).drop(1)).containsExactly("(from cluster other-c9)", "(partial trace: failed to combine)")
    }

    @Test
    fun `a partial trace with no message is marked partial alone`() {
        assertThat(render(request, notes = TraceNotes(partialMessage = ""))[1]).isEqualTo("(partial trace)")
    }

    @Test
    fun `control characters from span data print as escapes and add no line`() {
        val hostile = "\u001b[2J\r\nfake line"
        val detail =
            trace(
                span("root", startMs = 0, endMs = 10, service = "api\u001b[31m", host = "app0\u0007")
                    .copy(attributes = mapOf("k\t" to hostile)),
            )
        val plain = trace(span("root", startMs = 0, endMs = 10, service = "api", host = "app0").copy(attributes = mapOf("k" to "v")))
        val options = RenderOptions(attributes = true)
        val notes = TraceNotes(listOf("c\u009b1"), "too\nlarge")

        val lines = render(detail, options = options, notes = notes)

        assertThat(lines.joinToString("\n").filter { it.isISOControl() && it != '\n' }).isEmpty()
        assertThat(lines).hasSameSizeAs(render(plain, options = options, notes = TraceNotes(listOf("c1"), "too large")))
        assertThat(lines).containsExactly(
            "trace $id  start 00:00:00  duration 10.0ms  spans 1  services 1",
            "(from cluster c\\u009b1)",
            "(partial trace: too\\u000alarge)",
            "api\\u001b[31m root  10.0ms  self 10.0ms  app0\\u0007",
            "    k\\u0009=\\u001b[2J\\u000d\\u000afake line",
        )
    }

    @Test
    fun `each trim that hid something prints a footer naming its option`() {
        val tree = TreeOptions(minDuration = Duration.ofMillis(30), depth = 1)

        assertThat(render(request, tree).takeLast(2)).containsExactly("", "hid 3 spans under 30.0ms (--min-duration)")
        assertThat(render(request, TreeOptions(depth = 1)).last()).isEqualTo("cut 3 spans below depth 1 (--depth)")
        assertThat(render(request).last()).doesNotContain("--")
    }

    private fun wide(): TraceDetail =
        trace(
            span("root", startMs = 0, endMs = 1000),
            *(1..511).map { n -> span("s$n", "root", startMs = n.toLong(), endMs = n + 1L, operation = "op$n") }.toTypedArray(),
        )

    @Test
    fun `a tree of 512 lines is cut at 200 with a footer, and max-lines 0 prints every line`() {
        val capped = render(wide())
        val all = render(wide(), options = RenderOptions(maxLines = 0))

        assertThat(capped).hasSize(1 + 200 + 2)
        assertThat(capped.last()).isEqualTo("printed 200 of 512 lines (--max-lines 0 prints all)")
        assertThat(all).hasSize(1 + 512)
        assertThat(all.last()).doesNotContain("printed")
    }

    @Test
    fun `a cap equal to the line count prints no footer`() {
        assertThat(render(wide(), options = RenderOptions(maxLines = 512)).last()).doesNotContain("printed")
    }
}
