package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.VpcInfrastructure
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.CreateNetworkInterfaceRequest
import software.amazon.awssdk.services.ec2.model.CreateRouteTableRequest
import software.amazon.awssdk.services.ec2.model.DescribeInternetGatewaysRequest
import software.amazon.awssdk.services.ec2.model.DescribeNetworkInterfacesRequest
import software.amazon.awssdk.services.ec2.model.DescribeRouteTablesRequest
import software.amazon.awssdk.services.ec2.model.DescribeSecurityGroupsRequest
import software.amazon.awssdk.services.ec2.model.DescribeSubnetsRequest
import software.amazon.awssdk.services.ec2.model.DescribeVpcsRequest
import software.amazon.awssdk.services.ec2.model.Filter
import java.time.Duration
import java.util.UUID

/**
 * [VpcNetworks] against LocalStack EC2: [VpcNetworks.discover] finds a VPC's network, and
 * [VpcNetworks.teardown] leaves none of it, an extra security group and a detached network
 * interface included.
 *
 * Each test builds its own VPC with [ClusterVpc] on its own CIDR block.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VpcNetworksIntegrationTest {
    private lateinit var ec2Client: Ec2Client
    private lateinit var vpcService: EC2VpcService
    private lateinit var vpcNetworks: VpcNetworks
    private val eventBus = EventBus()

    @BeforeAll
    fun setupClients() {
        ec2Client = LocalStackClients.ec2Client()
        vpcService = EC2VpcService(ec2Client, eventBus, pollInterval = Duration.ofMillis(1))
        vpcNetworks = VpcNetworks(vpcService, eventBus)
    }

    private fun clusterNetwork(
        cidr: String,
        clusterName: String = "vnet-${UUID.randomUUID().toString().take(8)}",
    ): VpcInfrastructure {
        val clusterId = UUID.randomUUID().toString().take(8)
        val request =
            ClusterVpcRequest(
                clusterName = clusterName,
                clusterId = clusterId,
                recordedVpcId = null,
                cidr = cidr,
                region = SharedLocalStack.region(),
                zones = listOf("a", "b"),
                isOpen = true,
            )
        return ClusterVpc(vpcService, eventBus, externalIp = { "203.0.113.7" }).ensure(request) { _, _ -> }
    }

    /** A second security group, as an EKS cluster's own group would be. */
    private fun extraSecurityGroup(infra: VpcInfrastructure): String =
        vpcService.findOrCreateSecurityGroup(infra.vpcId, "extra-${infra.vpcId}", "extra group", Constants.Vpc.MARKER_TAGS)

    /**
     * A route table of the VPC's own beside its main one. The cluster network routes through the
     * main table, which goes with the VPC, so discovery and teardown deal with tables like this one.
     */
    private fun extraRouteTable(infra: VpcInfrastructure): String =
        ec2Client
            .createRouteTable(CreateRouteTableRequest.builder().vpcId(infra.vpcId).build())
            .routeTable()
            .routeTableId()

    private fun filter(
        name: String,
        values: Collection<String>,
    ): Filter =
        Filter
            .builder()
            .name(name)
            .values(values)
            .build()

    @Test
    fun `discover finds the subnets, route tables, gateway and security groups`() {
        val name = "vnet-discover-${UUID.randomUUID().toString().take(8)}"
        val infra = clusterNetwork("10.211.0.0/16", name)
        val extraGroup = extraSecurityGroup(infra)
        val routeTable = extraRouteTable(infra)

        val found = vpcNetworks.discover(infra.vpcId)

        assertThat(found.vpcName).isEqualTo(name)
        assertThat(found.subnetIds).containsExactlyInAnyOrderElementsOf(infra.subnetIds)
        assertThat(found.routeTableIds).containsExactly(routeTable)
        assertThat(found.internetGatewayId).isEqualTo(infra.internetGatewayId)
        assertThat(found.securityGroupIds).contains(infra.securityGroupId, extraGroup)
    }

    @Test
    fun `teardown leaves no subnet, route table, gateway, security group or VPC`() {
        val infra = clusterNetwork("10.212.0.0/16")
        val extraGroup = extraSecurityGroup(infra)
        val routeTable = extraRouteTable(infra)
        val errors = mutableListOf<String>()

        vpcNetworks.teardown(vpcNetworks.discover(infra.vpcId), errors)

        assertThat(errors).isEmpty()
        assertThat(ec2Client.describeVpcs(DescribeVpcsRequest.builder().filters(filter("vpc-id", listOf(infra.vpcId))).build()).vpcs())
            .isEmpty()
        assertThat(
            ec2Client.describeSubnets(DescribeSubnetsRequest.builder().filters(filter("subnet-id", infra.subnetIds)).build()).subnets(),
        ).isEmpty()
        assertThat(
            ec2Client
                .describeRouteTables(DescribeRouteTablesRequest.builder().filters(filter("route-table-id", listOf(routeTable))).build())
                .routeTables(),
        ).isEmpty()
        assertThat(
            ec2Client
                .describeInternetGateways(
                    DescribeInternetGatewaysRequest
                        .builder()
                        .filters(filter("internet-gateway-id", listOf(infra.internetGatewayId)))
                        .build(),
                ).internetGateways(),
        ).isEmpty()
        assertThat(
            ec2Client
                .describeSecurityGroups(
                    DescribeSecurityGroupsRequest
                        .builder()
                        .filters(filter("group-id", listOf(infra.securityGroupId, extraGroup)))
                        .build(),
                ).securityGroups(),
        ).isEmpty()
    }

    @Test
    fun `with deleteAvailableEnis a detached network interface is deleted and its subnet goes`() {
        val infra = clusterNetwork("10.213.0.0/16")
        val subnetId = infra.subnetIds.first()
        val eniId =
            ec2Client
                .createNetworkInterface(CreateNetworkInterfaceRequest.builder().subnetId(subnetId).build())
                .networkInterface()
                .networkInterfaceId()
        val errors = mutableListOf<String>()

        vpcNetworks.teardown(vpcNetworks.discover(infra.vpcId).copy(deleteAvailableEnis = true), errors)

        assertThat(errors).isEmpty()
        assertThat(
            ec2Client
                .describeNetworkInterfaces(
                    DescribeNetworkInterfacesRequest.builder().filters(filter("network-interface-id", listOf(eniId))).build(),
                ).networkInterfaces(),
        ).isEmpty()
        assertThat(
            ec2Client.describeSubnets(DescribeSubnetsRequest.builder().filters(filter("subnet-id", listOf(subnetId))).build()).subnets(),
        ).isEmpty()
    }
}
