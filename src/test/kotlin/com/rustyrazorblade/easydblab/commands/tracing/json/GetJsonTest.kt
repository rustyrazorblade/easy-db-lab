package com.rustyrazorblade.easydblab.commands.tracing.json

import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.tracing.TRACE_START
import com.rustyrazorblade.easydblab.services.tracing.TraceTree
import com.rustyrazorblade.easydblab.services.tracing.TreeOptions
import com.rustyrazorblade.easydblab.services.tracing.span
import com.rustyrazorblade.easydblab.services.tracing.trace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The hand-written writer of `tracing get --json`: the commas and brackets between roots, between
 * siblings and around children at every depth, read back by a real JSON parser.
 */
class GetJsonTest {
    @Test
    fun `two roots, each with siblings and a grandchild, parse back to the same tree`() {
        val detail =
            trace(
                span("a", startMs = 0, endMs = 100),
                span("a1", "a", startMs = 1, endMs = 10),
                span("a2", "a", startMs = 11, endMs = 20),
                span("a2x", "a2", startMs = 12, endMs = 13),
                span("a3", "a", startMs = 21, endMs = 30),
                span("b", startMs = 200, endMs = 300),
                span("b1", "b", startMs = 201, endMs = 210),
                span("b1x", "b1", startMs = 202, endMs = 203),
                span("b1y", "b1", startMs = 204, endMs = 205),
                span("b2", "b", startMs = 211, endMs = 220),
            )
        val options = TreeOptions(collapse = false)
        val json =
            GetJson(
                "0".repeat(32),
                TimeWindow(TRACE_START, TRACE_START.plusSeconds(3600)),
                partial = false,
                cluster = null,
                tree = TraceTree.build(detail, options),
                attributes = false,
            ).encode()

        val roots =
            Json
                .parseToJsonElement(json)
                .jsonObject
                .getValue("roots")
                .jsonArray
                .map { it.jsonObject }

        assertThat(roots.flatMap { outline(it, 0) }).containsExactly(
            "a",
            "  a1",
            "  a2",
            "    a2x",
            "  a3",
            "b",
            "  b1",
            "    b1x",
            "    b1y",
            "  b2",
        )
    }

    /** The node's span ID, then its children's, indented two spaces a level. The test tree is small, so recursion is fine. */
    private fun outline(
        node: JsonObject,
        depth: Int,
    ): List<String> =
        listOf("  ".repeat(depth) + node.getValue("spanId").jsonPrimitive.content) +
            node.getValue("children").jsonArray.flatMap { outline(it.jsonObject, depth + 1) }
}
