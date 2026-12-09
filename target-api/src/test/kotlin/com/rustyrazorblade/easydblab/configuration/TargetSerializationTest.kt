package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * How [ClusterStateManager] writes and reads the [Target] and the target's init settings: each under
 * the `type` its target registers, and a type no target registers fails naming the type and the file.
 */
class TargetSerializationTest {
    @TempDir
    lateinit var dir: File

    private val file by lazy { File(dir, CLUSTER_STATE) }

    @Test
    fun `the target and the init settings are written under the type their target registers`() {
        val state = fakeState()
        ClusterStateManager(file, fakeStateFormat()).replace(state)

        val saved = Json.parseToJsonElement(file.readText()).jsonObject
        val target = saved.getValue("target").jsonObject

        assertThat(target["profile"]).isEqualTo(JsonPrimitive("default"))
        assertThat(target.getValue("location").jsonObject["type"]).isEqualTo(JsonPrimitive(FAKE_TYPE))
        assertThat(target.getValue("infrastructure").jsonObject["type"]).isEqualTo(JsonPrimitive(FAKE_TYPE))
        assertThat(
            saved
                .getValue("initConfig")
                .jsonObject
                .getValue("target")
                .jsonObject["type"],
        ).isEqualTo(JsonPrimitive(FAKE_TYPE))
        assertThat(ClusterStateManager(file, fakeStateFormat()).load()).isEqualTo(state)
    }

    @Test
    fun `an unregistered location type fails at load, naming the type and the file`() {
        file.writeText("""{"name":"x","target":{"profile":"default","location":{"type":"mars","region":"r"}}}""")

        assertThatThrownBy { ClusterStateManager(file, fakeStateFormat()).load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("unknown location type 'mars'")
            .hasMessageContaining(file.absolutePath)
    }

    @Test
    fun `an unregistered infrastructure type fails at load, naming the type`() {
        file.writeText(
            """{"name":"x","target":{"profile":"default","location":{"type":"fake"},"infrastructure":{"type":"mars"}}}""",
        )

        assertThatThrownBy { ClusterStateManager(file, fakeStateFormat()).load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("unknown infrastructure type 'mars'")
    }

    @Test
    fun `an unregistered init settings type fails at load, naming the type`() {
        file.writeText("""{"name":"x","initConfig":{"target":{"type":"mars"}}}""")

        assertThatThrownBy { ClusterStateManager(file, fakeStateFormat()).load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("unknown init settings type 'mars'")
    }

    @Test
    fun `a location with no type fails at load, saying it records none`() {
        file.writeText("""{"name":"x","target":{"profile":"default","location":{"region":"r"}}}""")

        assertThatThrownBy { ClusterStateManager(file, fakeStateFormat()).load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("the location records no 'type'")
    }

    @Test
    fun `the legacy read runs on the parsed file before it is decoded`() {
        file.writeText("""{"name":"x"}""")
        val addsTarget =
            LegacyStateRead { tree ->
                JsonObject(tree + ("target" to Json.parseToJsonElement("""{"profile":"p","location":{"type":"fake","region":"r"}}""")))
            }

        val state = ClusterStateManager(file, fakeStateFormat(addsTarget)).load()

        assertThat(state.target).isEqualTo(Target("p", FakeLocation("r")))
        assertThat(state.region()).isEqualTo("r")
    }

    @Test
    fun `a target-less state has no region`() {
        val state = ClusterState(name = "x")

        assertThatThrownBy { state.region() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("records no target")
    }

    @Test
    fun `a location with no region fails the region read, naming the location`() {
        val state = ClusterState(name = "x", target = Target("default", FakeLocation()))

        assertThatThrownBy { state.region() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("FakeLocation")
    }

    @Test
    fun `updateInfrastructure replaces only the infrastructure of the target`() {
        val state = fakeState()

        state.updateInfrastructure { FakeInfrastructure("net-2") }

        assertThat(state.target).isEqualTo(Target("default", FakeLocation("region-1"), FakeInfrastructure("net-2")))
    }

    private fun fakeState() =
        ClusterState(
            name = "fake",
            clusterId = "00000000-0000-4000-8000-000000000001",
            initConfig = InitConfig(name = "fake", target = FakeInitConfig("image-1")),
            target = Target("default", FakeLocation("region-1"), FakeInfrastructure("net-1")),
        )
}
