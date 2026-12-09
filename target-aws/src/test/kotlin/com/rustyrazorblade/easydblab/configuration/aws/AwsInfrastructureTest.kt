package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.Infrastructure
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.OpenSearchClusterState
import com.rustyrazorblade.easydblab.configuration.SparkClusterState
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation
import com.rustyrazorblade.easydblab.onAws
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The accessors beside [AwsInfrastructure]: a change that leaves nothing recorded stores no
 * infrastructure, and the getters neutral code reads see nothing on another target instead of failing.
 */
class AwsInfrastructureTest {
    private val network = InfrastructureState("vpc-1", listOf("subnet-a"), "sg-1", "igw-1", "rtb-1")

    @Test
    fun `clearing the last recorded resource leaves no infrastructure, as before up`() {
        val state = ClusterState(name = "c").onAws(network = network)

        state.updateNetwork(null)
        state.openSearchDomain = null

        assertThat(state.target?.infrastructure).isNull()
    }

    @Test
    fun `clearing one resource keeps the others`() {
        val state = ClusterState(name = "c").onAws(network = network, emrCluster = SparkClusterState("j-1", "spark"))

        state.emrCluster = null

        assertThat(state.target?.infrastructure).isEqualTo(AwsInfrastructure(vpcId = "vpc-1", network = network))
    }

    @Test
    fun `the getters read nothing on a cluster whose infrastructure is not AWS`() {
        val state = ClusterState(name = "c", target = Target("default", AwsLocation(TestProfiles.REGION), OtherInfrastructure))

        assertThat(state.vpcId).isNull()
        assertThat(state.vpcSupplied).isFalse()
        assertThat(state.network).isNull()
        assertThat(state.emrCluster).isNull()
        assertThat(state.openSearchDomain).isNull()
    }

    @Test
    fun `a setter fails naming the infrastructure on a cluster that is not on AWS`() {
        val state = ClusterState(name = "c", target = Target("default", AwsLocation(TestProfiles.REGION), OtherInfrastructure))

        assertThatThrownBy { state.openSearchDomain = OpenSearchClusterState("os", "id") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("OtherInfrastructure")
        assertThat(state.target?.infrastructure).isEqualTo(OtherInfrastructure)
    }

    /** Another target's infrastructure. */
    private object OtherInfrastructure : Infrastructure
}
