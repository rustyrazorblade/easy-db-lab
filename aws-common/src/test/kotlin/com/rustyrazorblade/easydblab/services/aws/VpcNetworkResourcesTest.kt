package com.rustyrazorblade.easydblab.services.aws

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The VPC-wide interface delete is refused for a VPC the cluster does not own. */
class VpcNetworkResourcesTest {
    @Test
    fun `deleting available interfaces in a VPC the user supplied is refused`() {
        assertThatThrownBy { VpcNetworkResources(vpcId = "vpc-user", ownsVpc = false, deleteAvailableEnis = true) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("vpc-user")
    }
}
