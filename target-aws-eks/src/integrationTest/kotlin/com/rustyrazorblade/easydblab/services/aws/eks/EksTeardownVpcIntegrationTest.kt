package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.aws.ClusterVpc
import com.rustyrazorblade.easydblab.services.aws.ClusterVpcRequest
import com.rustyrazorblade.easydblab.services.aws.EC2VpcService
import com.rustyrazorblade.easydblab.services.aws.VpcNetworks
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.ec2.Ec2Client
import java.time.Duration
import java.util.UUID

/**
 * [EksNetwork] against LocalStack EC2, as `down` uses it: a VPC an EKS `up` made is found by
 * its cluster id tag alone, with no VPC id recorded, so a `down` after an `up` that stopped before
 * recording the id still finds it; [EksNetwork.teardown] then removes it; and another cluster's
 * VPC is never among the ones found.
 *
 * Each test uses its own cluster ids and CIDR blocks, so the shared backend's other VPCs cannot
 * affect what it reads.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EksTeardownVpcIntegrationTest {
    private lateinit var ec2: Ec2Client
    private lateinit var clusterVpc: ClusterVpc
    private lateinit var network: EksNetwork
    private val eventBus = EventBus()

    @BeforeAll
    fun setupClients() {
        ec2 = LocalStackClients.ec2Client()
        val vpcService = EC2VpcService(ec2, eventBus, pollInterval = Duration.ofMillis(1))
        clusterVpc = ClusterVpc(vpcService, eventBus, externalIp = { "203.0.113.7" })
        network = EksNetwork(vpcService, VpcNetworks(vpcService, eventBus))
    }

    @AfterAll
    fun closeClients() {
        ec2.close()
    }

    private fun newClusterId(): String = UUID.randomUUID().toString()

    /** Makes the VPC of [clusterId] on [cidr] as `up` does, without recording its id anywhere. */
    private fun upVpc(
        clusterId: String,
        cidr: String,
    ): String =
        clusterVpc
            .ensure(
                ClusterVpcRequest(
                    clusterName = "edl-eks-teardown-${clusterId.take(8)}",
                    clusterId = clusterId,
                    recordedVpcId = null,
                    cidr = cidr,
                    region = SharedLocalStack.region(),
                    zones = listOf("a", "b"),
                    tags = mapOf("Owner" to "owner@example.com"),
                    sshIngress = false,
                    dnsHostnames = true,
                ),
            ) { _, _ -> }
            .vpcId

    @Test
    fun `a VPC up made is found by its cluster id alone, and teardown removes it`() {
        val clusterId = newClusterId()
        val vpcId = upVpc(clusterId, "10.231.0.0/16")

        assertThat(network.vpcsTaggedWith(clusterId)).containsExactly(vpcId)

        assertThat(network.teardown(vpcId)).isEmpty()
        assertThat(network.exists(vpcId)).isFalse()
        assertThat(network.vpcsTaggedWith(clusterId)).isEmpty()
    }

    @Test
    fun `the VPC of another cluster id is not found`() {
        val clusterId = newClusterId()
        val otherClusterId = newClusterId()
        val vpcId = upVpc(clusterId, "10.232.0.0/16")
        val otherVpcId = upVpc(otherClusterId, "10.233.0.0/16")

        assertThat(network.vpcsTaggedWith(clusterId)).containsExactly(vpcId)
        assertThat(network.vpcsTaggedWith(otherClusterId)).containsExactly(otherVpcId)

        assertThat(network.teardown(vpcId) + network.teardown(otherVpcId)).isEmpty()
    }

    @Test
    fun `teardown of a VPC that is gone does nothing`() {
        val vpcId = upVpc(newClusterId(), "10.234.0.0/16")
        assertThat(network.teardown(vpcId)).isEmpty()

        assertThat(network.exists(vpcId)).isFalse()
        assertThat(network.teardown(vpcId)).isEmpty()
    }
}
