package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.aws.aws
import com.rustyrazorblade.easydblab.configuration.aws.awsStateSerializers
import com.rustyrazorblade.easydblab.configuration.aws.emrCluster
import com.rustyrazorblade.easydblab.configuration.aws.network
import com.rustyrazorblade.easydblab.configuration.aws.openSearchDomain
import com.rustyrazorblade.easydblab.configuration.aws.vpcId
import com.rustyrazorblade.easydblab.configuration.aws.vpcSupplied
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
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.time.Instant

/**
 * Pins the `state.json` shape across the move from Jackson to kotlinx.serialization (4a) and the move
 * of the region and the AWS fields under `target` (4b, #1270).
 *
 * Each fixture in `golden/` was written by the Jackson `ClusterStateManager` on main before 4a.
 * `legacy-input-state.json` is a hand-written state from an older release (no `networkMode`, a
 * `tailscaleActive` flag, no `cni`, an `isRunningCassandra` key); `legacy-saved-state.json` is what
 * the Jackson manager saved after loading it. Each fixture in `golden/4b/` is the same state as 4b
 * saves it, made from its `golden/` fixture with `jq` (the derived keys Jackson wrote from getters
 * dropped, the region and the AWS fields moved under `target`), not by the code under test. Each
 * fixture in `golden/4c/` is its `golden/4b/` fixture with `target.profile` removed (`jq
 * 'del(.target.profile)'`, #1398): the profile name moved to the workspace's `state.local.json`.
 * Loading a `golden/` or `golden/4b/` fixture and saving it must give its `golden/4c/` fixture, and a
 * `golden/4c/` fixture must save back unchanged.
 */
class ClusterStateGoldenTest {
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "full-state.json, 4c/full-state.json",
        "defaults-state.json, 4c/defaults-state.json",
        "spark-state.json, 4c/spark-state.json",
        "rich-state.json, 4c/rich-state.json",
        "partial-flush-state.json, 4c/partial-flush-state.json",
        "legacy-input-state.json, 4c/legacy-state.json",
        "4b/full-state.json, 4c/full-state.json",
        "4b/defaults-state.json, 4c/defaults-state.json",
        "4b/spark-state.json, 4c/spark-state.json",
        "4b/rich-state.json, 4c/rich-state.json",
        "4b/partial-flush-state.json, 4c/partial-flush-state.json",
        "4b/legacy-state.json, 4c/legacy-state.json",
        "4c/full-state.json, 4c/full-state.json",
        "4c/defaults-state.json, 4c/defaults-state.json",
        "4c/spark-state.json, 4c/spark-state.json",
        "4c/rich-state.json, 4c/rich-state.json",
        "4c/partial-flush-state.json, 4c/partial-flush-state.json",
        "4c/legacy-state.json, 4c/legacy-state.json",
    )
    fun `a state an earlier release wrote saves as its 4c fixture`(
        input: String,
        expected: String,
        @TempDir dir: File,
    ) {
        val original = File(dir, "original/state.json").apply { parentFile.mkdirs() }.apply { writeText(fixture(input)) }
        val saved = File(dir, "saved/state.json").apply { parentFile.mkdirs() }

        ClusterStateManager(saved, format).replace(ClusterStateManager(original, format).load())

        assertThat(differences(Json.parseToJsonElement(fixture(expected)), Json.parseToJsonElement(saved.readText()))).isEmpty()
    }

    @Test
    fun `every kind of field in the rich fixture decodes to its value`(
        @TempDir dir: File,
    ) {
        val state =
            ClusterStateManager(
                File(dir, "state.json").apply { writeText(fixture("rich-state.json")) },
                format,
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

    /**
     * A 4b state records the profile in `target.profile`; the save drops it, so `state.json` never
     * names a profile. Control: an optional `profile` on `Target` keeps the key.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "4b/full-state.json",
            "4b/defaults-state.json",
            "4b/spark-state.json",
            "4b/rich-state.json",
            "4b/partial-flush-state.json",
            "4b/legacy-state.json",
        ],
    )
    fun `a 4b input saves with no target profile`(
        input: String,
        @TempDir dir: File,
    ) {
        val original = File(dir, "original/state.json").apply { parentFile.mkdirs() }.apply { writeText(fixture(input)) }
        assertThat(
            Json
                .parseToJsonElement(fixture(input))
                .jsonObject
                .getValue("target")
                .jsonObject,
        ).containsKey("profile")
        val saved = File(dir, "saved/state.json").apply { parentFile.mkdirs() }

        ClusterStateManager(saved, format).replace(ClusterStateManager(original, format).load())

        assertThat(
            Json
                .parseToJsonElement(saved.readText())
                .jsonObject
                .getValue("target")
                .jsonObject,
        ).doesNotContainKey("profile")
    }

    @Test
    fun `the rich fixture's target and infrastructure decode to their values`(
        @TempDir dir: File,
    ) {
        val state =
            ClusterStateManager(
                File(dir, "state.json").apply { writeText(fixture("rich-state.json")) },
                format,
            ).load()

        assertThat(state.region()).isEqualTo("us-east-1")
        assertThat(state.vpcId).isEqualTo("vpc-0rich")
        assertThat(state.vpcSupplied).isTrue()
        assertThat(state.network)
            .isEqualTo(InfrastructureState("vpc-0rich", listOf("subnet-a", "subnet-b"), "sg-1", "igw-1", "rtb-1"))
        assertThat(state.emrCluster).isEqualTo(SparkClusterState("j-RICH", "rich-spark", null, "WAITING"))
        assertThat(
            state.openSearchDomain,
        ).isEqualTo(OpenSearchClusterState("rich-os", "123/rich-os", "vpc-rich.es.example", null, "Active"))
    }

    @Test
    fun `an older release's state loads its legacy keys into today's fields`(
        @TempDir dir: File,
    ) {
        val state =
            ClusterStateManager(
                File(dir, "state.json").apply { writeText(fixture("legacy-input-state.json")) },
                format,
            ).load()

        assertThat(state.networkMode).isEqualTo(NetworkMode.Tailscale)
        assertThat(state.initConfig?.cni).isEqualTo(CniMode.Flannel)
        assertThat(state.region()).isEqualTo("ap-south-1")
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
        /** The AWS format with the real legacy read. */
        val format = ClusterStateFormat(awsStateSerializers, LegacyTargetRead())
    }
}
