package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.CniMode
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * [InitConfig] names no target, so only the codec `ClusterStateManager` is given decides how its
 * target's settings reach `state.json`. With the AWS codec the AWS settings sit flat under
 * `initConfig`, beside the neutral fields, and load back into the AWS target.
 */
class FlatInitConfigCodecTest {
    private val config = InitConfig(name = "flat", target = AwsInitConfig(ami = "ami-0123456789abcdef0", ebsSize = 512))

    @Test
    fun withTheCodecAwsSettingsAreFlatUnderInitConfigAndLoadBack(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json")
        val manager = ClusterStateManager(file, FlatInitConfigCodec())

        manager.replace(ClusterState(name = "flat", initConfig = config))

        val initConfig =
            Json
                .parseToJsonElement(file.readText())
                .jsonObject
                .getValue("initConfig")
                .jsonObject
        assertThat(initConfig["ami"]).isEqualTo(JsonPrimitive("ami-0123456789abcdef0"))
        assertThat(initConfig["ebsSize"]).isEqualTo(JsonPrimitive(512))
        assertThat(initConfig["name"]).isEqualTo(JsonPrimitive("flat"))
        assertThat(initConfig).doesNotContainKey("target")
        assertThat(manager.load().initConfig).isEqualTo(config)
    }

    @Test
    fun anInitConfigWithOnlySomeKeysLoadsEveryOtherSettingAsItsDefault(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json").apply { writeText("""{"name":"old","initConfig":{"name":"old","ebsSize":64}}""") }

        val loaded = ClusterStateManager(file, FlatInitConfigCodec()).load().initConfig

        assertThat(loaded).isEqualTo(InitConfig(name = "old", cni = CniMode.Flannel, target = AwsInitConfig(ebsSize = 64)))
    }

    @Test
    fun aSaveWithAnotherTargetsSettingsFailsNamingTheTargetAndWritesNothing(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json")
        val other =
            InitConfig(
                name = "flat",
                target =
                    object : TargetInitConfig {
                        override val kind = "gcp"
                    },
            )

        assertThatThrownBy { ClusterStateManager(file, FlatInitConfigCodec()).replace(ClusterState(name = "flat", initConfig = other)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'gcp'")
        assertThat(file).doesNotExist()
        assertThat(dir.listFiles { f -> f.name.endsWith(".tmp") }).isEmpty()
    }
}
