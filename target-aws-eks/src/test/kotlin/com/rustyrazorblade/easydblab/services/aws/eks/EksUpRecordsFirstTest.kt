package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInfrastructure
import com.rustyrazorblade.easydblab.configuration.eks.EksNames
import com.rustyrazorblade.easydblab.configuration.eks.eksInfrastructure
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * `up` saves every resource name before it makes anything, so a `down` after a failure at any step
 * finds them all. Each case fails one create and reads the state file back with a fresh manager.
 */
class EksUpRecordsFirstTest {
    @TempDir
    lateinit var dir: File

    companion object {
        private val NAMES = AwsEksInfrastructure.of(EksNames.of(EksRig.NAME, EksRig.CLUSTER_ID))

        @JvmStatic
        fun failures(): List<Arguments> =
            listOf(
                Arguments.of("the network", { rig: EksRig -> rig.ec2.failNext("ModifyVpcAttribute", IllegalStateException("no VPC")) }),
                Arguments.of(
                    "the cluster",
                    { rig: EksRig -> rig.eks.failNext("CreateCluster", EksScenarios.eksFailure("no cluster today")) },
                ),
                Arguments.of(
                    "the node group",
                    { rig: EksRig -> rig.eks.failNext("CreateNodegroup", EksScenarios.eksFailure("no node group today")) },
                ),
            )
    }

    @ParameterizedTest(name = "a failed create of {0}")
    @MethodSource("failures")
    fun `a create that fails leaves every name and the VPC saved`(
        step: String,
        fail: (EksRig) -> Unit,
    ) {
        val rig = EksRig(dir)
        fail(rig)

        assertThat(runCatching { rig.provisioning.provision() }.isFailure).describedAs(step).isTrue()

        val saved = ClusterStateManager(File(dir, "state.json"), EksRig.format()).load().eksInfrastructure
        assertThat(saved).isNotNull
        assertThat(saved?.copy(vpcId = null, cidr = null, network = null)).isEqualTo(NAMES)
        assertThat(saved?.vpcId).isEqualTo("vpc-1")
    }
}
