package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInitConfig
import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import com.rustyrazorblade.easydblab.configuration.eks.EksNames
import com.rustyrazorblade.easydblab.services.lifecycle.ManagedInitRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * What `init` saves for an EKS cluster: the zones, the AMI type for the instance architecture, the
 * public endpoint's addresses, and the name check, which refuses a name EKS cannot take and never
 * cuts a long one.
 */
class EksInitSettingsTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { EksRig(dir) }

    companion object {
        private fun request(
            name: String = EksRig.NAME,
            instanceType: String = "m5.xlarge",
            zones: List<String> = emptyList(),
            open: Boolean = false,
        ) = ManagedInitRequest(name, nodeCount = 5, instanceType = instanceType, zones = zones, open = open, tags = mapOf("team" to "lab"))

        @JvmStatic
        fun names(): List<Arguments> =
            listOf(
                Arguments.of("dotted.name", false),
                Arguments.of("-leading-dash", false),
                Arguments.of("a".repeat(EksNames.maxNameLength() + 1), false),
                Arguments.of("a".repeat(EksNames.maxNameLength()), true),
                Arguments.of("demo_1-b", true),
            )

        @JvmStatic
        fun architectures(): List<Arguments> =
            listOf(
                Arguments.of("m5.xlarge", EksConstants.AMI_TYPE_X86, Arch.AMD64),
                Arguments.of("m7g.xlarge", EksConstants.AMI_TYPE_ARM, Arch.ARM64),
            )
    }

    @Test
    fun `the zones default to a, b and c, and the node count and tags reach the saved settings`() {
        val settings = rig.provisioning.initSettings(request())

        assertThat(settings.target)
            .isEqualTo(AwsEksInitConfig("m5.xlarge", 5, EksConstants.AMI_TYPE_X86, listOf("a", "b", "c"), tags = mapOf("team" to "lab")))
    }

    @Test
    fun `one zone is refused, naming --azs`() {
        assertThatThrownBy { rig.provisioning.initSettings(request(zones = listOf("a"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("--azs")
    }

    @ParameterizedTest(name = "{0} gives {1}")
    @MethodSource("architectures")
    fun `the instance architecture picks the AMI type`(
        instanceType: String,
        amiType: String,
        arch: Arch,
    ) {
        val settings = rig.provisioning.initSettings(request(instanceType = instanceType))

        assertThat((settings.target as AwsEksInitConfig).amiType).isEqualTo(amiType)
        assertThat(settings.arch).isEqualTo(arch)
    }

    @Test
    fun `--open opens the public endpoint to every address, and without it only the caller's address`() {
        val open = rig.provisioning.initSettings(request(open = true)).target as AwsEksInitConfig
        val closed = rig.provisioning.initSettings(request()).target as AwsEksInitConfig

        assertThat(rig.provisioning.publicAccessCidrs(open)).containsExactly("0.0.0.0/0")
        assertThat(rig.provisioning.publicAccessCidrs(closed)).containsExactly(EksRig.CALLER_CIDR)
    }

    @ParameterizedTest(name = "{0} accepted: {1}")
    @MethodSource("names")
    fun `a name EKS cannot take is refused, and a long one is never cut`(
        name: String,
        accepted: Boolean,
    ) {
        val attempt = runCatching { rig.provisioning.initSettings(request(name = name)) }

        assertThat(attempt.isSuccess).isEqualTo(accepted)
        attempt.exceptionOrNull()?.let { assertThat(it).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining(name) }
    }

    @Test
    fun `the longest accepted name gives a node group of exactly the EKS limit`() {
        val names = EksNames.of("a".repeat(EksNames.maxNameLength()), EksRig.CLUSTER_ID)

        assertThat(names.nodeGroup).hasSize(EksConstants.MAX_NAME_LENGTH)
        assertThat(EksConstants.MAX_NAME_LENGTH).isEqualTo(100)
    }
}
