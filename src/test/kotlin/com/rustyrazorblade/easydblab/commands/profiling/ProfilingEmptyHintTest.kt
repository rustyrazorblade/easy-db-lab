package com.rustyrazorblade.easydblab.commands.profiling

import com.rustyrazorblade.easydblab.common.TimeWindow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Instant
import java.time.ZoneOffset

/** [ProfilingEmptyHint]: the first line names the window and each filter given, escaped. */
class ProfilingEmptyHintTest {
    @ParameterizedTest
    @MethodSource("filters")
    fun `the hint names the window and the filters, then points at profiling services`(
        filters: List<String>,
        firstLine: String,
    ) {
        val window = TimeWindow(Instant.parse("2026-12-19T17:00:00Z"), Instant.parse("2026-12-19T18:00:00Z"))

        assertThat(ProfilingEmptyHint.render(window, ZoneOffset.UTC, filters)).isEqualTo(
            "$firstLine\nSee which services sent profiles: easy-db-lab profiling services",
        )
    }

    private companion object {
        const val BETWEEN = "between 2026-12-19T17:00:00Z and 2026-12-19T18:00:00Z."

        @JvmStatic
        fun filters(): List<Arguments> =
            listOf(
                Arguments.of(emptyList<String>(), "No profiles $BETWEEN"),
                Arguments.of(listOf("service cassandra"), "No profiles matched service cassandra $BETWEEN"),
                Arguments.of(listOf("service cassandra", "host db0"), "No profiles matched service cassandra, host db0 $BETWEEN"),
                Arguments.of(listOf("host db\u001b0"), "No profiles matched host db\\u001b0 $BETWEEN"),
            )
    }
}
