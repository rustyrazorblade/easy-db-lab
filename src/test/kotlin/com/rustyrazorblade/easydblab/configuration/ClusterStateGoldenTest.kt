package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigCodec
import com.rustyrazorblade.easydblab.configuration.aws.aws
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File
import java.time.Instant

/**
 * Pins the `state.json` shape across the move from Jackson to kotlinx.serialization.
 *
 * Each fixture in `golden/` was written by the Jackson `ClusterStateManager` on main before the move.
 * `legacy-input-state.json` is a hand-written state from an older release (no `networkMode`, a
 * `tailscaleActive` flag, no `cni`, an `isRunningCassandra` key); `legacy-saved-state.json` is what
 * the Jackson manager saved after loading it. Loading a fixture and saving it again must give the
 * same JSON, less the four derived keys Jackson wrote from getters and kotlinx never writes.
 */
class ClusterStateGoldenTest {
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "full-state.json, full-state.json",
        "defaults-state.json, defaults-state.json",
        "spark-state.json, spark-state.json",
        "rich-state.json, rich-state.json",
        "partial-flush-state.json, partial-flush-state.json",
        "legacy-input-state.json, legacy-saved-state.json",
    )
    fun `a state the Jackson manager wrote saves back to the same JSON less the derived keys`(
        input: String,
        expected: String,
        @TempDir dir: File,
    ) {
        val original = File(dir, "original/state.json").apply { parentFile.mkdirs() }.apply { writeText(fixture(input)) }
        val saved = File(dir, "saved/state.json").apply { parentFile.mkdirs() }

        ClusterStateManager(saved, FlatInitConfigCodec()).replace(ClusterStateManager(original, FlatInitConfigCodec()).load())

        val want = JsonObject(Json.parseToJsonElement(fixture(expected)).jsonObject - DERIVED_KEYS)
        assertThat(differences(want, Json.parseToJsonElement(saved.readText()))).isEmpty()
    }

    @Test
    fun `every kind of field in the rich fixture decodes to its value`(
        @TempDir dir: File,
    ) {
        val state =
            ClusterStateManager(
                File(dir, "state.json").apply { writeText(fixture("rich-state.json")) },
                FlatInitConfigCodec(),
            ).load()

        assertThat(state.createdAt).isEqualTo(Instant.parse("2026-12-01T10:00:00.123456789Z"))
        assertThat(state.hosts.keys).containsExactlyInAnyOrder(ServerType.Database, ServerType.Stress, ServerType.Control)
        assertThat(
            state.hosts
                .getValue(ServerType.Control)
                .single()
                .instanceId,
        ).isEmpty()
        assertThat(
            state.nodes
                .getValue("db0")
                .installed
                .getValue("trunk"),
        ).isEqualTo(
            InstalledVersion(
                "trunk",
                "21",
                listOf("21"),
                "3.12",
                CassandraSource.GIT,
                "https://git/cassandra.git",
                "trunk",
                "-Dno-checkstyle=true",
            ),
        )
        assertThat(
            (
                state.default.installed.values +
                    state.nodes
                        .getValue("db0")
                        .installed.values
            ).map { it.source },
        ).containsExactlyInAnyOrderElementsOf(CassandraSource.entries)
        assertThat(state.emrCluster).isEqualTo(SparkClusterState("j-RICH", "rich-spark", null, "WAITING"))
        assertThat(
            state.openSearchDomain,
        ).isEqualTo(OpenSearchClusterState("rich-os", "123/rich-os", "vpc-rich.es.example", null, "Active"))
        assertThat(state.infrastructure)
            .isEqualTo(InfrastructureState("vpc-0rich", "us-east-1", listOf("subnet-a", "subnet-b"), "sg-1", "igw-1", "rtb-1"))
        assertThat(state.tailFlush?.signals?.keys).containsExactly(TailSignal.LOGS, TailSignal.METRICS)
        assertThat(
            state.tailFlush
                ?.signals
                ?.get(TailSignal.METRICS)
                ?.completedAt,
        ).isEqualTo(Instant.parse("2026-12-01T12:00:01.5Z"))
        assertThat(state.networkMode).isEqualTo(NetworkMode.Direct)
        assertThat(state.infrastructureStatus).isEqualTo(InfrastructureStatus.DOWN)
        assertThat(state.runningKits).containsExactlyInAnyOrder("cassandra", "presto")
        assertThat(state.initConfig?.telemetryRedirect?.traces).isEqualTo("t:4320")
        assertThat(state.initConfig?.aws?.ami).isEqualTo("ami-0aa")
    }

    @Test
    fun `an older release's state loads its legacy keys into today's fields`(
        @TempDir dir: File,
    ) {
        val state =
            ClusterStateManager(
                File(dir, "state.json").apply { writeText(fixture("legacy-input-state.json")) },
                FlatInitConfigCodec(),
            ).load()

        assertThat(state.networkMode).isEqualTo(NetworkMode.Tailscale)
        assertThat(state.initConfig?.cni).isEqualTo(CniMode.Flannel)
        assertThat(state.initConfig?.region).isEqualTo("ap-south-1")
        assertThat(state.isInfrastructureUp()).isTrue()
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResource("golden/$name")) { "missing fixture golden/$name" }.readText()

    /** Each path where [actual] differs from [expected], with both values, so a failure names the field. */
    private fun differences(
        expected: JsonElement,
        actual: JsonElement,
        path: String = "$",
    ): List<String> =
        when {
            expected is JsonObject && actual is JsonObject ->
                (expected.keys + actual.keys).sorted().flatMap { key ->
                    val want = expected[key]
                    val got = actual[key]
                    when {
                        want == null -> listOf("$path.$key: not in the fixture, written as $got")
                        got == null -> listOf("$path.$key: in the fixture as $want, not written")
                        else -> differences(want, got, "$path.$key")
                    }
                }
            expected is JsonArray && actual is JsonArray && expected.size == actual.size ->
                expected.indices.flatMap { differences(expected[it], actual[it], "$path[$it]") }
            expected == actual -> emptyList()
            else -> listOf("$path: the fixture has $expected, written as $actual")
        }

    private companion object {
        /** The keys Jackson wrote from `ClusterState` getters; kotlinx writes only the constructor fields. */
        val DERIVED_KEYS = setOf("allInstanceIds", "controlHost", "isInfrastructureUp", "isRunningCassandra")
    }
}
