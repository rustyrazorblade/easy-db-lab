package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.InitConfigCodec
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * [InitConfig] names no target, so only the module `ClusterStateManager` is given decides how its
 * target's settings reach `state.json`. These tests show the module is what does it: with it the AWS
 * settings sit flat under `initConfig` and load back; without it the same file does not load.
 */
class FlatInitConfigModuleTest {
    private val config = InitConfig(name = "flat", target = AwsInitConfig(ami = "ami-0123456789abcdef0", ebsSize = 512))

    @Test
    fun withTheModuleAwsSettingsAreFlatUnderInitConfigAndLoadBack(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json")
        val manager = ClusterStateManager(file, FlatInitConfigModule())

        manager.replace(ClusterState(name = "flat", initConfig = config))

        assertThat(file.readText()).contains("\"ami\" : \"ami-0123456789abcdef0\"").doesNotContain("\"target\"")
        assertThat(manager.load().initConfig).isEqualTo(config)
    }

    @Test
    fun withoutTheModuleTheSameStateDoesNotLoad(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json")
        ClusterStateManager(file, FlatInitConfigModule()).replace(ClusterState(name = "flat", initConfig = config))

        assertThatThrownBy { ClusterStateManager(file, object : InitConfigCodec("none") {}).load() }
            .hasMessageContaining("target")
    }
}
