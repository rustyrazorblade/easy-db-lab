package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.network.CidrBlock
import com.rustyrazorblade.easydblab.services.aws.EC2VpcService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.ec2.Ec2Client
import java.time.Duration
import kotlin.random.Random

/**
 * Integration tests for EC2VpcService using LocalStack.
 *
 * Tests verify that VPC resource creation, idempotent find-or-create patterns,
 * route tables, and tag operations work correctly
 * through real AWS SDK API calls against a LocalStack EC2 endpoint.
 *
 * Uses the JVM-wide [SharedLocalStack] EC2 backend, shared with the other EC2
 * integration tests. VPC names, tag values, and the CIDR blocks used by the
 * whole-region queries ([EC2VpcService.listAllVpcCidrs], [EC2VpcService.findVpcByName],
 * [EC2VpcService.findVpcsByTag]) are unique to this class, and those assertions use
 * containment rather than exact global counts, so co-tenant EC2 resources cannot
 * affect these results.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EC2VpcServiceIntegrationTest {
    private lateinit var ec2Client: Ec2Client
    private lateinit var vpcService: EC2VpcService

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
    }

    @Nested
    inner class CreateVpc {
        @Test
        fun `should create VPC with correct CIDR and tags`() {
            val vpcId = vpcService.createVpc("test-create-vpc", "10.0.0.0/16", mapOf("env" to "test"))

            assertThat(vpcId).startsWith("vpc-")

            val tags = vpcService.getVpcTags(vpcId)
            assertThat(tags["Name"]).isEqualTo("test-create-vpc")
            assertThat(tags["env"]).isEqualTo("test")
        }

        @Test
        fun `should always create new VPC even with same name`() {
            val vpc1 = vpcService.createVpc("test-dup-vpc", "10.0.0.0/16", emptyMap())
            val vpc2 = vpcService.createVpc("test-dup-vpc", "10.1.0.0/16", emptyMap())

            assertThat(vpc1).isNotEqualTo(vpc2)
        }
    }

    @Nested
    inner class FindOrCreateSubnet {
        @Test
        fun `should create subnet when none exists`() {
            val vpcId = vpcService.createVpc("test-subnet-create", "10.0.0.0/16", emptyMap())

            val subnetId =
                vpcService.findOrCreateSubnet(
                    vpcId,
                    "test-subnet",
                    "10.0.0.0/19",
                    emptyMap(),
                )

            assertThat(subnetId).startsWith("subnet-")
        }

        @Test
        fun `should return existing subnet on second call`() {
            val vpcId = vpcService.createVpc("test-subnet-idempotent", "10.0.0.0/16", emptyMap())

            val first = vpcService.findOrCreateSubnet(vpcId, "idem-subnet", "10.0.0.0/19", emptyMap())
            val second = vpcService.findOrCreateSubnet(vpcId, "idem-subnet", "10.0.0.0/19", emptyMap())

            assertThat(first).isEqualTo(second)
        }
    }

    @Nested
    inner class FindOrCreateInternetGateway {
        @Test
        fun `should create and attach IGW`() {
            val vpcId = vpcService.createVpc("test-igw-create", "10.0.0.0/16", emptyMap())

            val igwId = vpcService.findOrCreateInternetGateway(vpcId, "test-igw", emptyMap())

            assertThat(igwId).startsWith("igw-")
            // Verify it's attached by looking it up
            val foundIgw = vpcService.findInternetGatewayByVpc(vpcId)
            assertThat(foundIgw).isEqualTo(igwId)
        }

        @Test
        fun `should return existing IGW on second call`() {
            val vpcId = vpcService.createVpc("test-igw-idempotent", "10.0.0.0/16", emptyMap())

            val first = vpcService.findOrCreateInternetGateway(vpcId, "idem-igw", emptyMap())
            val second = vpcService.findOrCreateInternetGateway(vpcId, "idem-igw", emptyMap())

            assertThat(first).isEqualTo(second)
        }
    }

    @Nested
    inner class EnsureRouteTable {
        @Test
        fun `should create default route to internet gateway`() {
            val vpcId = vpcService.createVpc("test-route", "10.0.0.0/16", emptyMap())
            val subnetId = vpcService.findOrCreateSubnet(vpcId, "route-subnet", "10.0.0.0/19", emptyMap())
            val igwId = vpcService.findOrCreateInternetGateway(vpcId, "route-igw", emptyMap())

            // Should not throw
            vpcService.ensureRouteTable(vpcId, subnetId, igwId)
        }

        @Test
        fun `should be idempotent when called twice`() {
            val vpcId = vpcService.createVpc("test-route-idem", "10.0.0.0/16", emptyMap())
            val subnetId = vpcService.findOrCreateSubnet(vpcId, "route-idem-subnet", "10.0.0.0/19", emptyMap())
            val igwId = vpcService.findOrCreateInternetGateway(vpcId, "route-idem-igw", emptyMap())

            vpcService.ensureRouteTable(vpcId, subnetId, igwId)
            // Second call should not throw
            vpcService.ensureRouteTable(vpcId, subnetId, igwId)
        }
    }

    @Nested
    inner class VpcTags {
        @Test
        fun `should return all tags from VPC`() {
            val vpcId =
                vpcService.createVpc(
                    "test-tags",
                    "10.0.0.0/16",
                    mapOf("ClusterId" to "abc123", "Environment" to "test"),
                )

            val tags = vpcService.getVpcTags(vpcId)

            assertThat(tags["Name"]).isEqualTo("test-tags")
            assertThat(tags["ClusterId"]).isEqualTo("abc123")
            assertThat(tags["Environment"]).isEqualTo("test")
        }

        @Test
        fun `should throw when VPC not found`() {
            assertThatThrownBy {
                vpcService.getVpcTags("vpc-nonexistent")
            }.isInstanceOf(Exception::class.java)
        }

        @Test
        fun `should add tags to existing VPC`() {
            val vpcId = vpcService.createVpc("test-add-tags", "10.0.0.0/16", emptyMap())

            vpcService.addTags(listOf(vpcId), mapOf("NewTag" to "new-value"))

            val tags = vpcService.getVpcTags(vpcId)
            assertThat(tags["NewTag"]).isEqualTo("new-value")
        }
    }

    @Nested
    inner class FindVpc {
        @Test
        fun `should find VPC by name`() {
            val vpcId = vpcService.createVpc("test-find-by-name", "10.0.0.0/16", emptyMap())

            val found = vpcService.findVpcByName("test-find-by-name")

            assertThat(found).isEqualTo(vpcId)
        }

        @Test
        fun `should return null when VPC name not found`() {
            assertThat(vpcService.findVpcByName("nonexistent-vpc-name")).isNull()
        }

        @Test
        fun `should find VPCs by tag`() {
            val vpcId =
                vpcService.createVpc(
                    "test-find-by-tag",
                    "10.0.0.0/16",
                    mapOf("SearchTag" to "search-value"),
                )

            val found = vpcService.findVpcsByTag("SearchTag", "search-value")

            assertThat(found).contains(vpcId)
        }

        @Test
        fun `should get VPC name`() {
            val vpcId = vpcService.createVpc("test-get-name", "10.0.0.0/16", emptyMap())

            assertThat(vpcService.getVpcName(vpcId)).isEqualTo("test-get-name")
        }
    }

    @Nested
    inner class ListAllVpcCidrs {
        @Test
        fun `returns CIDR blocks of all VPCs in region`() {
            vpcService.createVpc("test-cidr-list-1", "10.20.0.0/16", emptyMap())
            vpcService.createVpc("test-cidr-list-2", "10.21.0.0/16", emptyMap())

            val cidrs = vpcService.listAllVpcCidrs()

            assertThat(cidrs).contains("10.20.0.0/16", "10.21.0.0/16")
        }

        @Test
        fun `auto-selection picks non-conflicting CIDR based on listed VPCs`() {
            vpcService.createVpc("test-autoselect-a", "10.30.0.0/16", emptyMap())
            vpcService.createVpc("test-autoselect-b", "10.31.0.0/16", emptyMap())

            val existingCidrs = vpcService.listAllVpcCidrs()
            val selected =
                CidrBlock
                    .selectAvailable(existingCidrs, Random.Default)

            assertThat(existingCidrs).doesNotContain(selected.value)
        }
    }

    @Nested
    inner class ClusterScopedDiscovery {
        @Test
        fun `finds only the resources tagged with the cluster, not the user's or another cluster's`() {
            val vpcId = vpcService.createVpc("test-shared-vpc", "10.20.0.0/16", emptyMap())
            val mine = mapOf("ClusterId" to "cluster-mine")
            val other = mapOf("ClusterId" to "cluster-other")
            val mySubnet = vpcService.findOrCreateSubnet(vpcId, "mine-subnet", "10.20.0.0/24", mine)
            vpcService.findOrCreateSubnet(vpcId, "other-subnet", "10.20.1.0/24", other)
            vpcService.findOrCreateSubnet(vpcId, "user-subnet", "10.20.2.0/24", emptyMap())
            val mySg = vpcService.findOrCreateSecurityGroup(vpcId, "mine-sg", "mine", mine)
            vpcService.findOrCreateSecurityGroup(vpcId, "user-sg", "user", emptyMap())
            val myIgw = vpcService.findOrCreateInternetGateway(vpcId, "mine-igw", mine)

            val found = vpcService.findClusterResourcesInVpc(vpcId, "cluster-mine")

            assertThat(found.subnetIds).containsExactly(mySubnet)
            assertThat(found.securityGroupIds).containsExactly(mySg)
            assertThat(found.internetGatewayId).isEqualTo(myIgw)
            // The main route table carries the cluster's tag after `up` but belongs to the VPC.
            vpcService.ensureRouteTable(vpcId, mySubnet, myIgw, mine)
            assertThat(vpcService.findClusterResourcesInVpc(vpcId, "cluster-mine").routeTableIds).isEmpty()
            assertThat(vpcService.findClusterResourcesInVpc(vpcId, "no-such-cluster").subnetIds).isEmpty()
        }

        @Test
        fun `finds what carries both the marker and a ClusterId tag, whichever cluster, and nothing else or elsewhere`() {
            val vpcId = vpcService.createVpc("test-untagged-vpc", "10.23.0.0/16", emptyMap())
            val elsewhere = vpcService.createVpc("test-elsewhere-vpc", "10.24.0.0/16", emptyMap())
            val easyDbLab = mapOf("ClusterId" to "cluster-a", "easy_cass_lab" to "1")
            val otherEasyDbLab = mapOf("ClusterId" to "cluster-b", "easy_cass_lab" to "1")
            val subnetA = vpcService.findOrCreateSubnet(vpcId, "a-subnet", "10.23.0.0/24", easyDbLab)
            val subnetB = vpcService.findOrCreateSubnet(vpcId, "b-subnet", "10.23.1.0/24", otherEasyDbLab)
            vpcService.findOrCreateSubnet(vpcId, "user-subnet", "10.23.2.0/24", emptyMap())
            vpcService.findOrCreateSubnet(vpcId, "cluster-id-only-subnet", "10.23.3.0/24", mapOf("ClusterId" to "cluster-c"))
            vpcService.findOrCreateSubnet(vpcId, "marker-only-subnet", "10.23.4.0/24", mapOf("easy_cass_lab" to "1"))
            val sg = vpcService.findOrCreateSecurityGroup(vpcId, "a-sg", "a", easyDbLab)
            vpcService.findOrCreateSecurityGroup(vpcId, "user-sg", "user", emptyMap())
            vpcService.findOrCreateSubnet(elsewhere, "elsewhere-subnet", "10.24.0.0/24", easyDbLab)

            val found = vpcService.findEasyDbLabResourcesInVpc(vpcId)

            assertThat(found.subnetIds).containsExactlyInAnyOrder(subnetA, subnetB)
            assertThat(found.securityGroupIds).containsExactly(sg)
        }

        @Test
        fun `waiting for a subnet's interfaces returns at once when it has none, and for no subnets at all`() {
            val vpcId = vpcService.createVpc("test-eni-wait-vpc", "10.22.0.0/16", emptyMap())
            val subnet = vpcService.findOrCreateSubnet(vpcId, "eni-subnet", "10.22.0.0/24", emptyMap())

            vpcService.waitForNetworkInterfacesClearedInSubnets(listOf(subnet), 1_000)
            vpcService.waitForNetworkInterfacesClearedInSubnets(emptyList(), 1_000)
        }

        @Test
        fun `deleting the routes to a gateway leaves the route tables in place`() {
            val vpcId = vpcService.createVpc("test-route-vpc", "10.21.0.0/16", emptyMap())
            val subnet = vpcService.findOrCreateSubnet(vpcId, "route-subnet", "10.21.0.0/24", emptyMap())
            val igw = vpcService.findOrCreateInternetGateway(vpcId, "route-igw", emptyMap())
            vpcService.ensureRouteTable(vpcId, subnet, igw)

            fun routeTables() = ec2Client.describeRouteTables { it.filters({ f -> f.name("vpc-id").values(vpcId) }) }.routeTables()

            fun routesToIgw() = routeTables().flatMap { it.routes() }.filter { it.gatewayId() == igw }
            assertThat(routesToIgw()).hasSize(1)

            vpcService.deleteRoutesToInternetGateway(vpcId, igw)

            assertThat(routesToIgw()).isEmpty()
            assertThat(routeTables()).isNotEmpty()
        }
    }
}
