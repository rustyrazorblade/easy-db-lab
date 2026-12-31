package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.services.aws.eks.EksRig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * An EKS cluster's state, at each point `up` records it, reads back from `state.json` as it was
 * written, through the serializers the EKS plugin registers: the init settings and every recorded
 * name, VPC and network id.
 */
class AwsEksStateRoundTripTest {
    @TempDir
    lateinit var dir: File

    companion object {
        private val NAMES = AwsEksInfrastructure.of(EksNames.of(EksRig.NAME, EksRig.CLUSTER_ID))
        private val INIT = EksRig.DEFAULT_INIT.copy(endpointAccess = EksEndpointAccess.CALLER, zones = listOf("a", "c"))

        @JvmStatic
        fun recorded(): List<Arguments> =
            listOf(
                Arguments.of("names only", NAMES),
                Arguments.of("VPC made", NAMES.copy(vpcId = "vpc-1", cidr = "10.0.0.0/16")),
                Arguments.of(
                    "everything",
                    NAMES.copy(
                        vpcId = "vpc-1",
                        cidr = "10.0.0.0/16",
                        network = EksNetworkIds(listOf("subnet-a", "subnet-c"), "sg-1"),
                        kubernetesVersion = "1.33",
                    ),
                ),
            )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("recorded")
    fun `the recorded state reads back as it was written`(
        label: String,
        infrastructure: AwsEksInfrastructure,
    ) {
        val state =
            EksRig
                .initialState(EksRig.NAME, INIT)
                .copy(target = Target(AwsEksLocation(EksRig.REGION), infrastructure))
        val file = File(dir, "state.json")

        ClusterStateManager(file, EksRig.format()).replace(state)
        val read: ClusterState = ClusterStateManager(file, EksRig.format()).load()

        assertThat(read).describedAs(label).isEqualTo(state)
        assertThat(read.eksInfrastructure).isEqualTo(infrastructure)
        assertThat(read.initConfig?.eks).isEqualTo(INIT)
    }
}
