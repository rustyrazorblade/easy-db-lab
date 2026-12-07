package com.rustyrazorblade.easydblab.configuration

import com.fasterxml.jackson.databind.ObjectMapper
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigModule
import com.rustyrazorblade.easydblab.configuration.aws.aws
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import kotlin.reflect.KClass
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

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

        ClusterStateManager(saved, FlatInitConfigModule()).replace(ClusterStateManager(original, FlatInitConfigModule()).load())

        assertThat(mapper.readTree(saved)).isEqualTo(mapper.readTree(original))
    }

    @Test
    fun `the flat AWS fields of a state written by main load into the AWS target`(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json").apply { writeText(fixtureText("full-state.json")) }

        val initConfig = requireNotNull(ClusterStateManager(file, FlatInitConfigModule()).load().initConfig)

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
    fun `the flat state shape has every neutral field and every AWS field`() {
        val neutral = constructorNames(InitConfig::class) - "target"
        val aws = constructorNames(AwsInitConfig::class)

        assertThat(constructorNames(FlatInitConfig::class)).containsExactlyInAnyOrderElementsOf(neutral + aws)
    }

    @Test
    fun `an init config with no field at its default saves and loads unchanged`(
        @TempDir dir: File,
    ) {
        assertThat(fieldsAtDefault(NON_DEFAULT, InitConfig(target = AwsInitConfig()))).isEmpty()
        assertThat(fieldsAtDefault(NON_DEFAULT.aws, AwsInitConfig())).isEmpty()
        val manager = ClusterStateManager(File(dir, "state.json"), FlatInitConfigModule())

        manager.replace(ClusterState(name = "x", initConfig = NON_DEFAULT))

        assertThat(manager.load().initConfig).isEqualTo(NON_DEFAULT)
    }

    @Test
    fun `saving a cluster on another target fails naming it and keeps the existing state`(
        @TempDir dir: File,
    ) {
        val file = File(dir, "state.json").apply { writeText(fixtureText("full-state.json")) }
        val before = file.readText()

        assertThatThrownBy {
            ClusterStateManager(file, FlatInitConfigModule()).update { it.initConfig = InitConfig(target = OtherTarget) }
        }.rootCause()
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'other'")
            .hasMessageContaining("state.json cannot save")
        assertThat(file).hasContent(before)
        assertThat(dir.listFiles().orEmpty().map { it.name }).noneMatch { it.endsWith(".tmp") }
    }

    /** A target that is not AWS, which the flat `state.json` shape cannot hold. */
    private object OtherTarget : TargetInitConfig {
        override val kind = "other"
    }

    private fun fixtureText(name: String): String =
        requireNotNull(javaClass.getResource("initconfig/$name")) { "missing fixture initconfig/$name" }.readText()

    private fun constructorNames(type: KClass<*>): List<String> =
        requireNotNull(type.primaryConstructor) { "${type.simpleName} has no primary constructor" }
            .parameters
            .mapNotNull { it.name }

    /** The names of the constructor fields of [value] that still equal their value in [defaults]. */
    private fun <T : Any> fieldsAtDefault(
        value: T,
        defaults: T,
    ): List<String> {
        val names = constructorNames(value::class).toSet()
        return value::class
            .memberProperties
            .filter { it.name in names && it.getter.call(value) == it.getter.call(defaults) }
            .map { it.name }
    }

    private companion object {
        /** Every neutral and AWS field set to a value other than its default. */
        val NON_DEFAULT =
            InitConfig(
                dbInstances = 5,
                stressInstances = 2,
                instanceType = "r7i.2xlarge",
                stressInstanceType = "c7i.xlarge",
                azs = listOf("b", "c"),
                region = "eu-west-1",
                name = "every-field",
                open = true,
                controlInstances = 2,
                controlInstanceType = "m7i.xlarge",
                tags = mapOf("team" to "lab"),
                dbArch = "ARM64",
                appArch = "ARM64",
                controlArch = "ARM64",
                cidr = "10.9.0.0/16",
                cni = CniMode.Flannel,
                telemetryRedirect =
                    TelemetryRedirect(
                        metrics = "https://metrics.example.com",
                        logs = "https://logs.example.com",
                        traces = "https://traces.example.com",
                        profiles = "https://profiles.example.com",
                    ),
                tenant = "acme",
                target =
                    AwsInitConfig(
                        ami = "ami-0fedcba9876543210",
                        ebsType = "io2",
                        ebsSize = 1024,
                        ebsIops = 9000,
                        ebsThroughput = 500,
                        ebsOptimized = true,
                        sparkEnabled = true,
                        sparkMasterInstanceType = "m7i.8xlarge",
                        sparkWorkerInstanceType = "r7i.8xlarge",
                        sparkWorkerCount = 9,
                        sparkReleaseLabel = "emr-6.15.0",
                        opensearchEnabled = true,
                        opensearchInstanceType = "r7g.xlarge.search",
                        opensearchInstanceCount = 6,
                        opensearchVersion = "2.15",
                        opensearchEbsSize = 400,
                    ),
            )
    }
}
