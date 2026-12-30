package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.SubnetId
import com.rustyrazorblade.easydblab.providers.aws.VpcId
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.DescribeInternetGatewaysRequest
import software.amazon.awssdk.services.ec2.model.DescribeRouteTablesRequest
import software.amazon.awssdk.services.ec2.model.DescribeSecurityGroupsRequest
import software.amazon.awssdk.services.ec2.model.DescribeSubnetsRequest
import software.amazon.awssdk.services.ec2.model.DescribeVpcAttributeRequest
import software.amazon.awssdk.services.ec2.model.DescribeVpcsRequest
import software.amazon.awssdk.services.ec2.model.Filter
import software.amazon.awssdk.services.ec2.model.Tag
import software.amazon.awssdk.services.ec2.model.VpcAttributeName
import java.time.Duration
import java.util.UUID

/**
 * [ClusterVpc] against LocalStack EC2: a recorded VPC is resumed and never made twice, the VPC id is
 * recorded before any subnet, every resource carries the caller's, marker and cluster-id tags, the
 * SSH rule follows `sshIngress`, and `dnsHostnames` turns on both DNS attributes.
 *
 * Every test uses its own cluster id and CIDR block, so the shared LocalStack backend's other VPCs
 * cannot affect what it reads.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClusterVpcIntegrationTest {
    private lateinit var ec2Client: Ec2Client
    private lateinit var vpcService: EC2VpcService
    private val eventBus = EventBus()

    @BeforeAll
    fun setupClients() {
        ec2Client = LocalStackClients.ec2Client()
        vpcService = EC2VpcService(ec2Client, eventBus, pollInterval = Duration.ofMillis(1))
    }

    private fun request(
        clusterId: String,
        cidr: String,
        recordedVpcId: VpcId? = null,
    ): ClusterVpcRequest =
        ClusterVpcRequest(
            clusterName = "cvpc-$clusterId",
            clusterId = clusterId,
            recordedVpcId = recordedVpcId,
            cidr = cidr,
            region = SharedLocalStack.region(),
            zones = listOf("a", "b"),
            tags = mapOf("team" to "db", "Owner" to "owner@example.com"),
            fixedTags = mapOf(Constants.Vpc.BUCKET_TAG_KEY to "a-bucket"),
            isOpen = true,
        )

    private fun clusterVpc(service: VpcService = vpcService) = ClusterVpc(service, eventBus, externalIp = { "203.0.113.7" })

    private fun newClusterId(): String = UUID.randomUUID().toString().take(8)

    private fun vpcsOfCluster(clusterId: String): List<String> = vpcService.findVpcsByTag(Constants.Vpc.CLUSTER_ID_TAG_KEY, clusterId)

    @Test
    fun `ensure twice with the recorded VPC gives one VPC`() {
        val clusterId = newClusterId()
        var recorded: VpcId? = null

        val first = clusterVpc().ensure(request(clusterId, "10.201.0.0/16")) { vpcId, _ -> recorded = vpcId }
        val second = clusterVpc().ensure(request(clusterId, "10.201.0.0/16", recordedVpcId = recorded)) { _, _ -> }

        assertThat(second.vpcId).isEqualTo(first.vpcId)
        assertThat(second.subnetIds).containsExactlyElementsOf(first.subnetIds)
        assertThat(vpcsOfCluster(clusterId)).containsExactly(first.vpcId)
    }

    @Test
    fun `a subnet step that fails leaves the VPC id recorded`() {
        val clusterId = newClusterId()
        val failingSubnets =
            object : VpcService by vpcService {
                override fun findOrCreateSubnet(
                    vpcId: VpcId,
                    name: String,
                    cidr: String,
                    tags: Map<String, String>,
                    availabilityZone: String?,
                ): SubnetId = error("subnet create failed")
            }
        val recorded = mutableListOf<Pair<VpcId, String>>()

        assertThatThrownBy {
            clusterVpc(failingSubnets).ensure(request(clusterId, "10.202.0.0/16")) { vpcId, cidr -> recorded += vpcId to cidr }
        }.hasMessageContaining("subnet create failed")

        assertThat(recorded).hasSize(1)
        assertThat(recorded.single().second).isEqualTo("10.202.0.0/16")
        assertThat(vpcsOfCluster(clusterId)).containsExactly(recorded.single().first)
    }

    @Test
    fun `every resource carries the caller's, marker and cluster-id tags, and the VPC the fixed tags`() {
        val clusterId = newClusterId()
        val infra = clusterVpc().ensure(request(clusterId, "10.203.0.0/16")) { _, _ -> }
        val expected =
            mapOf("team" to "db", "Owner" to "owner@example.com", Constants.Vpc.CLUSTER_ID_TAG_KEY to clusterId) +
                Constants.Vpc.MARKER_TAGS

        val vpcTags =
            ec2Client
                .describeVpcs(DescribeVpcsRequest.builder().vpcIds(infra.vpcId).build())
                .vpcs()
                .single()
                .tags()
        val subnetTags =
            ec2Client
                .describeSubnets(DescribeSubnetsRequest.builder().subnetIds(infra.subnetIds).build())
                .subnets()
                .map { it.tags() }
        val gatewayTags =
            ec2Client
                .describeInternetGateways(DescribeInternetGatewaysRequest.builder().internetGatewayIds(infra.internetGatewayId).build())
                .internetGateways()
                .single()
                .tags()
        // The subnets route through the VPC's main table, which ensureRouteTable tags.
        val routeTableTags =
            ec2Client
                .describeRouteTables(
                    DescribeRouteTablesRequest
                        .builder()
                        .filters(
                            Filter
                                .builder()
                                .name("vpc-id")
                                .values(infra.vpcId)
                                .build(),
                            Filter
                                .builder()
                                .name("association.main")
                                .values("true")
                                .build(),
                        ).build(),
                ).routeTables()
                .map { it.tags() }
        val securityGroupTags =
            ec2Client
                .describeSecurityGroups(DescribeSecurityGroupsRequest.builder().groupIds(infra.securityGroupId).build())
                .securityGroups()
                .single()
                .tags()

        assertThat(vpcTags.asMap()).containsAllEntriesOf(expected).containsEntry(Constants.Vpc.BUCKET_TAG_KEY, "a-bucket")
        assertThat(subnetTags).hasSize(2).allSatisfy { assertThat(it.asMap()).containsAllEntriesOf(expected) }
        assertThat(gatewayTags.asMap()).containsAllEntriesOf(expected)
        assertThat(routeTableTags).isNotEmpty.allSatisfy { assertThat(it.asMap()).containsAllEntriesOf(expected) }
        assertThat(securityGroupTags.asMap()).containsAllEntriesOf(expected)
    }

    @Test
    fun `with sshIngress false the security group has no port 22 rule`() {
        val clusterId = newClusterId()

        val infra = clusterVpc().ensure(request(clusterId, "10.204.0.0/16").copy(sshIngress = false)) { _, _ -> }

        val permissions =
            ec2Client
                .describeSecurityGroups(DescribeSecurityGroupsRequest.builder().groupIds(infra.securityGroupId).build())
                .securityGroups()
                .single()
                .ipPermissions()
        assertThat(permissions).isNotEmpty
        assertThat(permissions).noneSatisfy { assertThat(it.fromPort()).isEqualTo(Constants.Network.SSH_PORT) }
    }

    @Test
    fun `with dnsHostnames the VPC has DNS support and DNS hostnames on`() {
        val clusterId = newClusterId()

        val infra = clusterVpc().ensure(request(clusterId, "10.205.0.0/16").copy(dnsHostnames = true)) { _, _ -> }

        val support =
            ec2Client.describeVpcAttribute(
                DescribeVpcAttributeRequest
                    .builder()
                    .vpcId(infra.vpcId)
                    .attribute(VpcAttributeName.ENABLE_DNS_SUPPORT)
                    .build(),
            )
        val hostnames =
            ec2Client.describeVpcAttribute(
                DescribeVpcAttributeRequest
                    .builder()
                    .vpcId(infra.vpcId)
                    .attribute(VpcAttributeName.ENABLE_DNS_HOSTNAMES)
                    .build(),
            )
        assertThat(support.enableDnsSupport().value()).isTrue()
        assertThat(hostnames.enableDnsHostnames().value()).isTrue()
    }

    private fun List<Tag>.asMap(): Map<String, String> = associate { it.key() to it.value() }
}
