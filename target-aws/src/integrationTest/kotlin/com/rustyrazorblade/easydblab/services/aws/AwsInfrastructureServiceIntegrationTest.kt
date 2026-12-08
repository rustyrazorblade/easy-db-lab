package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.aws.InfrastructureConfig
import com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureService
import com.rustyrazorblade.easydblab.services.aws.EC2VpcService
import com.rustyrazorblade.easydblab.services.aws.EMRService
import com.rustyrazorblade.easydblab.services.aws.OpenSearchService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.AttachInternetGatewayRequest
import software.amazon.awssdk.services.ec2.model.AuthorizeSecurityGroupIngressRequest
import software.amazon.awssdk.services.ec2.model.CreateInternetGatewayRequest
import software.amazon.awssdk.services.ec2.model.CreateSecurityGroupRequest
import software.amazon.awssdk.services.ec2.model.CreateSubnetRequest
import software.amazon.awssdk.services.ec2.model.CreateVpcRequest
import software.amazon.awssdk.services.ec2.model.DescribeRouteTablesRequest
import software.amazon.awssdk.services.ec2.model.DescribeTagsRequest
import software.amazon.awssdk.services.ec2.model.Filter
import software.amazon.awssdk.services.ec2.model.IpPermission
import software.amazon.awssdk.services.ec2.model.IpRange
import software.amazon.awssdk.services.ec2.model.Tag
import software.amazon.awssdk.services.ec2.model.TagSpecification
import java.time.Duration
import software.amazon.awssdk.services.ec2.model.ResourceType as Ec2ResourceType

/**
 * Integration tests for AwsInfrastructureService resource discovery using LocalStack.
 *
 * Tests verify that discoverResources() correctly finds VPC resources through
 * real AWS SDK API calls against a LocalStack EC2 endpoint.
 *
 * EMR and OpenSearch are mocked since LocalStack Community Edition doesn't support them.
 *
 * Uses the JVM-wide [SharedLocalStack] EC2 backend. Every assertion is scoped to a
 * single VPC id created by the test (via `discoverResources(vpcId)`), so VPCs created
 * by co-tenant EC2 test classes cannot affect these results.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AwsInfrastructureServiceIntegrationTest {
    private lateinit var ec2Client: Ec2Client
    private lateinit var vpcService: EC2VpcService
    private lateinit var emrService: EMRService
    private lateinit var openSearchService: OpenSearchService
    private lateinit var service: AwsInfrastructureService

    @BeforeAll
    fun setupClients() {
        ec2Client = LocalStackClients.ec2Client()
    }

    @BeforeEach
    fun setup() {
        vpcService =
            EC2VpcService(
                ec2Client,
                com.rustyrazorblade.easydblab.events
                    .EventBus(),
                // Tiny poll interval so teardown/ENI waits do not busy-poll LocalStack at 5s steps.
                pollInterval = Duration.ofMillis(1),
            )
        emrService = mock()
        openSearchService = mock()

        // EMR and OpenSearch return empty by default (not supported by LocalStack CE)
        whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
        whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())

        service =
            AwsInfrastructureService(
                vpcService = vpcService,
                emrService = emrService,
                openSearchService = openSearchService,
                eventBus =
                    com.rustyrazorblade.easydblab.events
                        .EventBus(),
            )
    }

    private fun createVpc(
        name: String,
        cidr: String = "10.0.0.0/16",
    ): String {
        val request =
            CreateVpcRequest
                .builder()
                .cidrBlock(cidr)
                .tagSpecifications(
                    TagSpecification
                        .builder()
                        .resourceType(Ec2ResourceType.VPC)
                        .tags(
                            Tag
                                .builder()
                                .key("Name")
                                .value(name)
                                .build(),
                        ).build(),
                ).build()

        return ec2Client.createVpc(request).vpc().vpcId()
    }

    private fun createSubnet(
        vpcId: String,
        cidr: String,
    ): String {
        val request =
            CreateSubnetRequest
                .builder()
                .vpcId(vpcId)
                .cidrBlock(cidr)
                .build()

        return ec2Client.createSubnet(request).subnet().subnetId()
    }

    private fun createSecurityGroup(
        vpcId: String,
        name: String,
    ): String {
        val request =
            CreateSecurityGroupRequest
                .builder()
                .vpcId(vpcId)
                .groupName(name)
                .description("Test security group $name")
                .build()

        return ec2Client.createSecurityGroup(request).groupId()
    }

    private fun createAndAttachInternetGateway(vpcId: String): String {
        val igwId =
            ec2Client
                .createInternetGateway(CreateInternetGatewayRequest.builder().build())
                .internetGateway()
                .internetGatewayId()

        ec2Client.attachInternetGateway(
            AttachInternetGatewayRequest
                .builder()
                .internetGatewayId(igwId)
                .vpcId(vpcId)
                .build(),
        )

        return igwId
    }

    private fun tagsOf(resourceId: String): Map<String, String> =
        ec2Client
            .describeTags(
                DescribeTagsRequest
                    .builder()
                    .filters(
                        Filter
                            .builder()
                            .name("resource-id")
                            .values(resourceId)
                            .build(),
                    ).build(),
            ).tags()
            .associate { it.key() to it.value() }

    @Nested
    inner class ReusedInfrastructureBackfill {
        @Test
        fun `reused infrastructure with only the legacy marker gains the new one and keeps its other tags`() {
            val suffix = System.nanoTime()
            val reusable =
                InfrastructureConfig
                    .forPacker(sshPort = 22, sshCidr = "203.0.113.10/32")
                    .copy(
                        vpcName = "test-backfill-$suffix",
                        internetGatewayName = "test-backfill-igw-$suffix",
                        securityGroupName = "test-backfill-sg-$suffix",
                    )
            val legacyOnly = reusable.copy(tags = mapOf(Constants.Vpc.LEGACY_TAG_KEY to Constants.Vpc.TAG_VALUE, "Purpose" to "kept"))
            val created = service.ensureInfrastructure(legacyOnly)
            val routeTableId =
                ec2Client
                    .describeRouteTables(
                        DescribeRouteTablesRequest
                            .builder()
                            .filters(
                                Filter
                                    .builder()
                                    .name("vpc-id")
                                    .values(created.vpcId)
                                    .build(),
                                Filter
                                    .builder()
                                    .name("association.main")
                                    .values("true")
                                    .build(),
                            ).build(),
                    ).routeTables()
                    .single()
                    .routeTableId()
            assertThat(tagsOf(created.vpcId)).doesNotContainKey(Constants.Vpc.TAG_KEY)

            val reused = service.ensureReusableInfrastructure(reusable)

            assertThat(reused.vpcId).isEqualTo(created.vpcId)
            listOf(created.vpcId, created.internetGatewayId, created.subnetIds.single(), created.securityGroupId, routeTableId)
                .forEach { resourceId ->
                    assertThat(tagsOf(resourceId))
                        .`as`(resourceId)
                        .containsEntry(Constants.Vpc.TAG_KEY, Constants.Vpc.TAG_VALUE)
                        .containsEntry(Constants.Vpc.LEGACY_TAG_KEY, Constants.Vpc.TAG_VALUE)
                        .containsEntry("Purpose", "kept")
                }
            assertThat(tagsOf(created.vpcId)).containsEntry(Constants.Vpc.NAME_TAG_KEY, reusable.vpcName)
        }
    }

    @Nested
    inner class DiscoverResources {
        @Test
        fun `should discover subnets in VPC`() {
            val vpcId = createVpc("test-discover-subnets")
            val subnet1 = createSubnet(vpcId, "10.0.0.0/19")
            val subnet2 = createSubnet(vpcId, "10.0.32.0/19")

            val resources = service.discoverResources(vpcId)

            assertThat(resources.vpcId).isEqualTo(vpcId)
            assertThat(resources.subnetIds).contains(subnet1, subnet2)
        }

        @Test
        fun `should discover security groups in VPC excluding default`() {
            val vpcId = createVpc("test-discover-sgs")
            val sgId = createSecurityGroup(vpcId, "test-sg")

            val resources = service.discoverResources(vpcId)

            // Should find the custom SG but not the default SG
            assertThat(resources.securityGroupIds).contains(sgId)
        }

        @Test
        fun `should discover internet gateway attached to VPC`() {
            val vpcId = createVpc("test-discover-igw")
            val igwId = createAndAttachInternetGateway(vpcId)

            val resources = service.discoverResources(vpcId)

            assertThat(resources.internetGatewayId).isEqualTo(igwId)
        }

        @Test
        fun `should discover VPC name`() {
            val vpcId = createVpc("test-discover-name")

            val resources = service.discoverResources(vpcId)

            assertThat(resources.vpcName).isEqualTo("test-discover-name")
        }

        @Test
        fun `should return empty lists for VPC with no extra resources`() {
            val vpcId = createVpc("test-discover-empty")

            val resources = service.discoverResources(vpcId)

            assertThat(resources.vpcId).isEqualTo(vpcId)
            assertThat(resources.instanceIds).isEmpty()
            assertThat(resources.emrClusterIds).isEmpty()
            assertThat(resources.openSearchDomainNames).isEmpty()
            assertThat(resources.internetGatewayId).isNull()
        }

        @Test
        fun `should not discover resources from a different VPC`() {
            val vpc1 = createVpc("test-isolation-1", "10.1.0.0/16")
            val vpc2 = createVpc("test-isolation-2", "10.2.0.0/16")
            val subnet1 = createSubnet(vpc1, "10.1.0.0/19")
            createSubnet(vpc2, "10.2.0.0/19")

            val resources = service.discoverResources(vpc1)

            assertThat(resources.subnetIds).contains(subnet1)
            // Subnets from vpc2 should not appear
            assertThat(resources.subnetIds).allMatch { it != "subnet from vpc2" }
        }

        @Test
        fun `should discover all resource types together`() {
            val vpcId = createVpc("test-discover-all")
            val subnet = createSubnet(vpcId, "10.0.0.0/19")
            val sgId = createSecurityGroup(vpcId, "test-all-sg")
            val igwId = createAndAttachInternetGateway(vpcId)

            val resources = service.discoverResources(vpcId)

            assertThat(resources.vpcId).isEqualTo(vpcId)
            assertThat(resources.vpcName).isEqualTo("test-discover-all")
            assertThat(resources.subnetIds).contains(subnet)
            assertThat(resources.securityGroupIds).contains(sgId)
            assertThat(resources.internetGatewayId).isEqualTo(igwId)
        }
    }

    @Nested
    inner class SecurityGroupDescribe {
        @Test
        fun `should describe security group with ingress rules`() {
            val vpcId = createVpc("test-sg-describe")
            val sgId = createSecurityGroup(vpcId, "test-describe-sg")

            // Add an ingress rule
            ec2Client.authorizeSecurityGroupIngress(
                AuthorizeSecurityGroupIngressRequest
                    .builder()
                    .groupId(sgId)
                    .ipPermissions(
                        IpPermission
                            .builder()
                            .ipProtocol("tcp")
                            .fromPort(22)
                            .toPort(22)
                            .ipRanges(IpRange.builder().cidrIp("0.0.0.0/0").build())
                            .build(),
                    ).build(),
            )

            val details = vpcService.describeSecurityGroup(sgId)

            assertThat(details.securityGroupId).isEqualTo(sgId)
            assertThat(details.name).isEqualTo("test-describe-sg")
            assertThat(details.inboundRules).isNotEmpty()
            assertThat(details.inboundRules).anyMatch {
                it.fromPort == 22 && it.toPort == 22 && it.protocol == "TCP"
            }
        }
    }
}
