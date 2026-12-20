package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

/** The TraceQL that `tracing search`'s options render to (design D2). */
class TraceQlTest {
    private val base = TraceCriteria.Filter(cluster = "lab-1", service = "cassandra")

    private fun rendered(
        filter: TraceCriteria.Filter,
        order: TraceOrder = TraceOrder.ANY,
    ): String = TraceQl.render(filter, order)

    @Test
    fun `the bare filter scopes to the cluster and the service and selects the host`() {
        assertThat(rendered(base))
            .isEqualTo("""{ resource.cluster = "lab-1" && resource.service.name = "cassandra" } | select(resource.host.name)""")
    }

    @Test
    fun `every option adds its clause inside the one spanset`() {
        val filter =
            base.copy(
                operation = "Execute",
                host = "db0",
                attributes = mapOf("table" to "kv"),
                minDuration = Duration.ofMillis(500),
                maxDuration = Duration.ofSeconds(2),
            )

        assertThat(rendered(filter)).isEqualTo(
            """{ resource.cluster = "lab-1" && resource.service.name = "cassandra" && name = "Execute" """ +
                """&& resource.host.name = "db0" && ."table" = "kv" && traceDuration >= 500ms && traceDuration <= 2s } """ +
                "| select(resource.host.name)",
        )
    }

    @Test
    fun `errors adds a second spanset that is also scoped to the cluster`() {
        assertThat(rendered(base.copy(errorsOnly = true))).isEqualTo(
            """{ resource.cluster = "lab-1" && resource.service.name = "cassandra" } """ +
                """&& { resource.cluster = "lab-1" && status = error } | select(resource.host.name)""",
        )
    }

    @Test
    fun `every spanset holds the cluster clause, whatever options are set`() {
        val filters =
            listOf(
                base,
                base.copy(errorsOnly = true),
                base.copy(operation = "op", host = "h", attributes = mapOf("k" to "v"), minDuration = Duration.ofMillis(1)),
            )

        filters.forEach { filter ->
            val spansets = rendered(filter).substringBefore(" | select").split(" && { ")
            assertThat(spansets).allSatisfy { assertThat(it).contains("""resource.cluster = "lab-1"""") }
        }
    }

    @Test
    fun `quotes and backslashes are escaped in values and in attribute keys`() {
        val filter = base.copy(service = """we"ird\svc""", attributes = mapOf("""k"e\y""" to """v"a\l"""))

        assertThat(rendered(filter))
            .contains("""resource.service.name = "we\"ird\\svc"""")
            .contains(""" && ."k\"e\\y" = "v\"a\\l" """)
    }

    @Test
    fun `an attribute key is always quoted, so a dash is not a subtraction`() {
        assertThat(rendered(base.copy(attributes = mapOf("foo-bar" to "x")))).contains(""" && ."foo-bar" = "x" """)
    }

    @Test
    fun `integers, decimals and booleans are sent unquoted and anything else as a string`() {
        val filter =
            base.copy(
                attributes =
                    linkedMapOf(
                        "n" to "42",
                        "neg" to "-7",
                        "ratio" to "0.25",
                        "on" to "true",
                        "off" to "false",
                        "ver" to "1.2.3",
                        "word" to "True",
                        "hex" to "0x1f",
                        "code" to "007",
                        "big" to "99999999999999999999",
                        "lead" to "01.5",
                    ),
            )

        assertThat(rendered(filter))
            .contains(""" && ."n" = 42 """)
            .contains(""" && ."neg" = -7 """)
            .contains(""" && ."ratio" = 0.25 """)
            .contains(""" && ."on" = true """)
            .contains(""" && ."off" = false """)
            .contains(""" && ."ver" = "1.2.3" """)
            .contains(""" && ."word" = "True" """)
            .contains(""" && ."hex" = "0x1f" """)
            .contains(""" && ."code" = "007" """)
            .contains(""" && ."big" = "99999999999999999999" """)
            .contains(""" && ."lead" = "01.5" """)
    }

    @Test
    fun `durations use the largest TraceQL unit that is exact`() {
        fun durationClause(duration: Duration): String =
            rendered(base.copy(minDuration = duration)).substringAfter("traceDuration >= ").substringBefore(" }")

        assertThat(durationClause(Duration.ofHours(48))).isEqualTo("48h")
        assertThat(durationClause(Duration.ofMinutes(90))).isEqualTo("90m")
        assertThat(durationClause(Duration.ofSeconds(2))).isEqualTo("2s")
        assertThat(durationClause(Duration.ofMillis(1500))).isEqualTo("1500ms")
        assertThat(durationClause(Duration.ofNanos(2_000))).isEqualTo("2us")
        assertThat(durationClause(Duration.ofNanos(7))).isEqualTo("7ns")
    }

    @Test
    fun `the most recent hint is added only for the recent order, after the select`() {
        assertThat(rendered(base, TraceOrder.RECENT)).endsWith("| select(resource.host.name) with(most_recent=true)")
        assertThat(rendered(base.copy(errorsOnly = true), TraceOrder.RECENT)).endsWith(" with(most_recent=true)")
        assertThat(rendered(base, TraceOrder.ANY)).doesNotContain("most_recent")
    }
}
