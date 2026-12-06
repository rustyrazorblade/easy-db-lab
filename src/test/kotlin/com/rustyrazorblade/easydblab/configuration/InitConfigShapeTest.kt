package com.rustyrazorblade.easydblab.configuration

import com.fasterxml.jackson.databind.ObjectMapper
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.aws
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File

/**
 * Pins the `state.json` shape of [InitConfig]. Each fixture was written by main's serializer before
 * the split into a neutral [InitConfig] and its target fields, so a state written before the split
 * must load and save again with the same paths and the same values.
 */
class InitConfigShapeTest {
    private val mapper = ObjectMapper()

    @ParameterizedTest
    @ValueSource(strings = ["full-state.json", "defaults-state.json"])
    fun `a state written by main loads and saves with the same paths and values`(
        fixture: String,
        @TempDir dir: File,
    ) {
        val original = File(dir, "original/state.json").apply { parentFile.mkdirs() }
        original.writeText(fixtureText(fixture))
        val saved = File(dir, "saved/state.json").apply { parentFile.mkdirs() }

        ClusterStateManager(saved).replace(ClusterStateManager(original).load())

        assertThat(mapper.readTree(saved)).isEqualTo(mapper.readTree(original))
    }

    @Test
    fun `the flat AWS fields of a state written by main load into the AWS target`(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json").apply { writeText(fixtureText("full-state.json")) }

        val initConfig = requireNotNull(ClusterStateManager(file).load().initConfig)

        assertThat(initConfig.aws).isEqualTo(
            AwsInitConfig(
                ami = "ami-0123456789abcdef0",
                ebsType = "gp3",
                ebsSize = 512,
                ebsIops = 6000,
                ebsThroughput = 250,
                ebsOptimized = true,
                sparkEnabled = true,
                sparkMasterInstanceType = "m7i.4xlarge",
                sparkWorkerInstanceType = "r7i.4xlarge",
                sparkWorkerCount = 7,
                sparkReleaseLabel = "emr-7.1.0",
                opensearchEnabled = true,
                opensearchInstanceType = "r7g.large.search",
                opensearchInstanceCount = 4,
                opensearchVersion = "2.13",
                opensearchEbsSize = 300,
            ),
        )
        assertThat(initConfig.name).isEqualTo("shape")
        assertThat(initConfig.tenant).isEqualTo("acme")
    }

    @Test
    fun `a cluster on another target fails naming it when its AWS settings are read`() {
        assertThatThrownBy { InitConfig(target = OtherTarget).aws }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'other'")
    }

    @Test
    fun `saving a cluster on another target fails naming it and writes no state`(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json")

        assertThatThrownBy { ClusterStateManager(file).replace(ClusterState(name = "x", initConfig = InitConfig(target = OtherTarget))) }
            .rootCause()
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'other'")
        assertThat(file).doesNotExist()
    }

    /** A target that is not AWS, which the flat `state.json` shape cannot hold. */
    private object OtherTarget : TargetInitConfig {
        override val kind = "other"
    }

    private fun fixtureText(name: String): String =
        requireNotNull(javaClass.getResource("initconfig/$name")) { "missing fixture initconfig/$name" }.readText()
}
