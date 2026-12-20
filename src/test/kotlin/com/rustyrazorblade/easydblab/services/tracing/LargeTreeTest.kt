package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.commands.tracing.RenderOptions
import com.rustyrazorblade.easydblab.commands.tracing.TreeRender
import com.rustyrazorblade.easydblab.commands.tracing.json.GetJson
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.TraceDetail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Duration
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

/**
 * A wide and a deep trace through every step: build, fold, trim and the critical path (TD14,
 * PERF-12). Each runs on a thread with a small stack, so a step that recursed per level would
 * overflow on the 10,000-deep chain whatever the test JVM's default stack size is, and the timeout
 * catches a step that went quadratic on the 100,000-span fan-out.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class LargeTreeTest {
    private val fanOut: TraceDetail =
        TraceDetail(
            traceId = "0".repeat(32),
            spans =
                listOf(span("root", startMs = 0, endMs = 2 * SIBLINGS.toLong())) +
                    (0 until SIBLINGS).map { n ->
                        span("s$n", "root", startMs = 2L * n, endMs = 2L * n + 1, operation = "read")
                    },
        )

    private val chain: TraceDetail =
        TraceDetail(
            traceId = "0".repeat(32),
            spans =
                (0 until DEPTH).map { level ->
                    span("c$level", parent = if (level == 0) null else "c${level - 1}", startMs = 0, endMs = DEPTH - level.toLong())
                },
        )

    @Test
    fun `a fan-out of 100,000 spans folds to one line`() {
        val tree = onSmallStack { TraceTree.build(fanOut) }

        assertThat(treeLines(tree.roots)).containsExactly("root", "  ×$SIBLINGS read")
        assertThat(tree.totals.spanCount).isEqualTo(SIBLINGS + 1)
    }

    @Test
    fun `a fan-out of 100,000 sequential spans is all on the critical path`() {
        val tree = onSmallStack { TraceTree.build(fanOut, TreeOptions(criticalPath = true)) }

        assertThat(tree.roots.single().children).hasSize(SIBLINGS)
    }

    @Test
    fun `a fan-out of 100,000 spans trims and counts`() {
        val tree = onSmallStack { TraceTree.build(fanOut, TreeOptions(collapse = false, depth = 1)) }

        assertThat(treeLines(tree.roots)).containsExactly("root")
        assertThat(tree.hidden.belowDepth).isEqualTo(SIBLINGS)
    }

    @Test
    fun `a 10,000-deep chain builds and folds`() {
        val tree = onSmallStack { TraceTree.build(chain) }

        assertThat(treeLines(tree.roots)).hasSize(DEPTH)
        assertThat(tree.totals.spanCount).isEqualTo(DEPTH)
    }

    @Test
    fun `a 10,000-deep chain is all on the critical path`() {
        val tree = onSmallStack { TraceTree.build(chain, TreeOptions(criticalPath = true)) }

        assertThat(treeLines(tree.roots)).hasSize(DEPTH)
    }

    @Test
    fun `a 10,000-deep chain trims by duration and depth`() {
        val tree =
            onSmallStack {
                TraceTree.build(chain, TreeOptions(minDuration = Duration.ofMillis(DEPTH / 2L + 1), depth = DEPTH / 4))
            }

        assertThat(treeLines(tree.roots)).hasSize(DEPTH / 4)
        assertThat(tree.hidden).isEqualTo(HiddenSpans(belowMinDuration = DEPTH / 2, belowDepth = DEPTH / 4))
    }

    @Test
    fun `a fan-out of 100,000 spans renders every line, and a 10,000-deep chain renders under the cap`() {
        val noFold = TreeOptions(collapse = false)
        val all =
            onSmallStack { render(TraceTree.build(fanOut, noFold), noFold, RenderOptions(maxLines = 0)) }
        val capped = onSmallStack { render(TraceTree.build(chain), TreeOptions(), RenderOptions()) }

        assertThat(all.lines()).hasSize(SIBLINGS + 2)
        assertThat(capped.lines().last()).isEqualTo("printed 200 of $DEPTH lines (--max-lines 0 prints all)")
    }

    @Test
    fun `a 10,000-deep chain renders every line with max-lines 0`() {
        // About 100M characters of indent: the output itself, so it is built once and checked
        // without splitting it into lines.
        val all = onSmallStack { render(TraceTree.build(chain), TreeOptions(), RenderOptions(maxLines = 0)) }

        assertThat(all.count { it == '\n' }).isEqualTo(DEPTH)
        assertThat(all.substring(all.lastIndexOf('\n') + 1)).startsWith("  ".repeat(DEPTH - 1) + "svc c${DEPTH - 1}  ")
    }

    @Test
    fun `a 10,000-deep chain encodes as JSON that parses back to the whole chain`() {
        val tree = TraceTree.build(chain)
        val json =
            onSmallStack {
                GetJson("0".repeat(32), TimeWindow(TRACE_START, TRACE_START.plusSeconds(3600)), false, null, tree, false).encode()
            }

        var node: JsonObject? =
            onStack(PARSER_STACK_BYTES) { Json.parseToJsonElement(json) }
                .jsonObject
                .getValue("roots")
                .jsonArray
                .single()
                .jsonObject
        val ids = mutableListOf<String>()
        while (node != null) {
            ids += node.getValue("spanId").jsonPrimitive.content
            node =
                node
                    .getValue("children")
                    .jsonArray
                    .singleOrNull()
                    ?.jsonObject
        }

        assertThat(ids).isEqualTo((0 until DEPTH).map { "c$it" })
    }

    private fun render(
        tree: TraceTree,
        options: TreeOptions,
        renderOptions: RenderOptions,
    ): String =
        TreeRender("0".repeat(32), TimeWindow(TRACE_START, TRACE_START.plusSeconds(3600)), ZoneOffset.UTC, options, renderOptions)
            .render(tree)

    private fun <T : Any> onSmallStack(work: () -> T): T = onStack(SMALL_STACK_BYTES, work)

    private fun <T : Any> onStack(
        stackBytes: Long,
        work: () -> T,
    ): T {
        var result: T? = null
        var failure: Throwable? = null
        val thread =
            Thread(null, {
                runCatching(work).onSuccess { result = it }.onFailure { failure = it }
            }, "large-tree", stackBytes)
        thread.start()
        thread.join()
        failure?.let { throw it }
        return checkNotNull(result) { "the work produced no result" }
    }

    private companion object {
        const val SIBLINGS = 100_000
        const val DEPTH = 10_000
        const val SMALL_STACK_BYTES = 256L * 1024

        /** kotlinx.serialization parses nested arrays by recursion, so reading the chain back needs a large stack. */
        const val PARSER_STACK_BYTES = 256L * 1024 * 1024
    }
}
