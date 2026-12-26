package com.rustyrazorblade.easydblab.configuration.grafana

import com.rustyrazorblade.easydblab.configuration.grafana.ClusterFilterGuards.Language
import com.rustyrazorblade.easydblab.configuration.grafana.ClusterFilterGuards.Query
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

/**
 * No dashboard shows a wall-clock async-profiler session as CPU (issue 1412).
 *
 * Pyroscope turns a wall-only upload's running-thread samples into `process_cpu`, so every profile
 * panel target or link that can return async-profiler CPU excludes `asprof_event="wall"`. Template
 * variables are pickers and are not checked.
 */
class AsprofWallExclusionTest {
    @ParameterizedTest(name = "{0}: {1} {2}")
    @MethodSource("selectors")
    fun `a profile query that can return async-profiler CPU must exclude wall uploads`(
        case: String,
        profileType: String?,
        selector: String,
        misses: Boolean,
    ) {
        val query = Query(case, Language.PROFILES, selector, profileType = profileType)

        assertThat(AsprofWallGuards.missesWallExclusion(query)).isEqualTo(misses)
    }

    @Test
    fun `a bare picker variable is not flagged, and a bare panel target beside it is`() {
        val dashboard =
            Json
                .parseToJsonElement(
                    """
                    {"templating": {"list": [
                      {"name": "application", "type": "query", "datasource": {"type": "grafana-pyroscope-datasource"},
                       "query": {"labelName": "service_name", "profileTypeId": "$CPU\",profiler=\"${'$'}profiler"}}]},
                     "panels": [
                      {"title": "CPU", "type": "flamegraph", "datasource": {"type": "grafana-pyroscope-datasource"},
                       "targets": [{"profileTypeId": "$CPU", "labelSelector": "{profiler=\"${'$'}profiler\"}"}]}]}
                    """.trimIndent(),
                ).jsonObject

        val missing = ClusterFilterGuards.queries(dashboard).filter(AsprofWallGuards::missesWallExclusion).map { it.where }

        assertThat(missing).containsExactly("panel 'CPU'")
    }

    @Test
    fun `every core and kit dashboard excludes wall uploads from async-profiler CPU`() {
        val missing =
            DashboardFiles.all().flatMap { file ->
                ClusterFilterGuards
                    .queries(Json.parseToJsonElement(file.readText()).jsonObject)
                    .filter(AsprofWallGuards::missesWallExclusion)
                    .map { "${file.path} ${it.where}: ${it.profileType} ${it.text}" }
            }

        assertThat(DashboardFiles.all()).isNotEmpty
        assertThat(missing).isEmpty()
    }

    companion object {
        private const val CPU = "process_cpu:cpu:nanoseconds:cpu:nanoseconds"
        private const val VARIABLE_TYPE = "\${profile_type}"
        private const val WALL_TYPE = "wall:wall:nanoseconds:wall:nanoseconds"
        private const val ALLOC_TYPE = "memory:alloc_in_new_tlab_bytes:bytes:space:bytes"

        @JvmStatic
        fun selectors(): Stream<Arguments> =
            Stream.of(
                // The negative controls: async-profiler CPU with no exclusion.
                Arguments.of("asprof cpu, no exclusion", CPU, """{service_name="x",profiler="asprof"}""", true),
                Arguments.of("profiler variable, no exclusion", CPU, """{profiler="${'$'}profiler"}""", true),
                Arguments.of("braced profiler variable, no exclusion", CPU, """{profiler="${'$'}{profiler}"}""", true),
                Arguments.of("variable type, no exclusion", VARIABLE_TYPE, """{profiler="${'$'}profiler"}""", true),
                Arguments.of("no type of its own, no exclusion", null, """{profiler="asprof"}""", true),
                Arguments.of("a lookalike label does not exclude", CPU, """{profiler="asprof",my_asprof_event!="wall"}""", true),
                Arguments.of("excluding another event does not exclude wall", CPU, """{profiler="asprof",asprof_event!="cpu"}""", true),
                Arguments.of(
                    "a variable is not the literal exclusion",
                    VARIABLE_TYPE,
                    """{profiler="${'$'}profiler",asprof_event!="${'$'}{excluded_asprof_event}"}""",
                    true,
                ),
                // Excluded.
                Arguments.of("asprof cpu, excluded", CPU, """{profiler="asprof",asprof_event!="wall"}""", false),
                Arguments.of("profiler variable, excluded", CPU, """{profiler="${'$'}profiler", asprof_event != "wall"}""", false),
                Arguments.of("variable type, excluded", VARIABLE_TYPE, """{profiler="${'$'}{profiler}",asprof_event!="wall"}""", false),
                // Cannot return async-profiler CPU.
                Arguments.of("ebpf only", CPU, """{profiler="ebpf"}""", false),
                Arguments.of("no profiler matcher", CPU, """{service_name="x"}""", false),
                Arguments.of("wall type", WALL_TYPE, """{profiler="asprof"}""", false),
                Arguments.of("alloc type", ALLOC_TYPE, """{profiler="asprof"}""", false),
            )
    }
}
