package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.providers.aws.AwsTimeoutException
import com.rustyrazorblade.easydblab.providers.aws.ClusterVpcResources
import com.rustyrazorblade.easydblab.providers.aws.InfrastructureConfig
import com.rustyrazorblade.easydblab.providers.aws.IngressAuthorization
import com.rustyrazorblade.easydblab.providers.aws.SecurityGroupRule
import com.rustyrazorblade.easydblab.providers.aws.VpcNetworkingConfig
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import software.amazon.awssdk.core.exception.SdkClientException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Tests for AwsInfrastructureService.
 *
 * Verifies resource discovery, correct teardown order, error handling,
 * and support for different teardown modes.
 */
class AwsInfrastructureServiceTest {
    private lateinit var vpcService: VpcService
    private lateinit var emrService: EMRService
    private lateinit var openSearchService: OpenSearchService
    private lateinit var service: AwsInfrastructureService
    private val eventBus = EventBus()

    @BeforeEach
    fun setup() {
        vpcService = mock()
        emrService = mock()
        openSearchService = mock()
        service =
            AwsInfrastructureService(
                vpcService = vpcService,
                emrService = emrService,
                openSearchService = openSearchService,
                eventBus = eventBus,
            )
    }

    /**
     * A VPC supplied with `init --vpc` belongs to the user and may hold other clusters. Teardown
     * removes only what carries this cluster's ClusterId tag and never the VPC.
     */
    @Nested
    inner class TeardownClusterInSuppliedVpc {
        private val vpcId = "vpc-supplied"
        private val clusterId = "cluster-b"

        private fun clusterOwned(igw: String? = "igw-b") =
            ClusterVpcResources(
                instanceIds = listOf("i-b1", "i-b2"),
                subnetIds = listOf("subnet-b"),
                securityGroupIds = listOf("sg-b"),
                internetGatewayId = igw,
                routeTableIds = listOf("rtb-b"),
            )

        @BeforeEach
        fun stubDiscovery() {
            whenever(vpcService.getVpcName(vpcId)).thenReturn("user-vpc")
            whenever(vpcService.findClusterResourcesInVpc(vpcId, clusterId)).thenReturn(clusterOwned())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
        }

        @Test
        fun `removes only the cluster's tagged resources and never deletes the VPC`() {
            val result = service.teardownClusterInSuppliedVpc(vpcId, clusterId)

            assertThat(result.success).isTrue()
            verify(vpcService).terminateInstances(listOf("i-b1", "i-b2"))
            verify(vpcService).revokeSecurityGroupRules("sg-b")
            verify(vpcService).deleteSecurityGroup("sg-b")
            verify(vpcService).deleteRouteTable("rtb-b")
            verify(vpcService).deleteSubnet("subnet-b")
            verify(vpcService).detachInternetGateway("igw-b", vpcId)
            verify(vpcService).deleteInternetGateway("igw-b")
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `discovers by cluster tag, never by VPC membership`() {
            service.teardownClusterInSuppliedVpc(vpcId, clusterId)

            verify(vpcService, never()).findInstancesInVpc(any())
            verify(vpcService, never()).findSubnetsInVpc(any())
            verify(vpcService, never()).findSecurityGroupsInVpc(any())
            verify(vpcService, never()).findInternetGatewayByVpc(any())
            verify(vpcService, never()).findRouteTablesInVpc(any())
            verify(vpcService, never()).findNatGatewaysInVpc(any())
            // EMR clusters and OpenSearch domains are looked for in the cluster's own subnets only.
            verify(emrService).findClustersInVpc(vpcId, listOf("subnet-b"))
            verify(openSearchService).findDomainsInVpc(listOf("subnet-b"))
        }

        @Test
        fun `waits only for the cluster's own subnets to drain and removes the route to its gateway`() {
            service.teardownClusterInSuppliedVpc(vpcId, clusterId)

            verify(vpcService).waitForNetworkInterfacesClearedInSubnets(eq(listOf("subnet-b")), any())
            verify(vpcService, never()).waitForNetworkInterfacesCleared(any(), any())
            verify(vpcService).deleteRoutesToInternetGateway(vpcId, "igw-b")
        }

        @Test
        fun `a failed subnet delete is reported and the VPC is still kept`() {
            whenever(vpcService.deleteSubnet("subnet-b")).thenThrow(SdkClientException.create("DependencyViolation"))

            val result = service.teardownClusterInSuppliedVpc(vpcId, clusterId)

            assertThat(result.success).isFalse()
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `dry run lists the cluster's resources, deletes nothing and says the VPC is kept`() {
            val result = service.teardownClusterInSuppliedVpc(vpcId, clusterId, dryRun = true)

            assertThat(result.success).isTrue()
            val previewed = result.resourcesDeleted.single()
            assertThat(previewed.ownsVpc).isFalse()
            assertThat(previewed.instanceIds).containsExactly("i-b1", "i-b2")
            assertThat(previewed.summary()).contains("kept")
            verify(vpcService, never()).terminateInstances(any())
            verify(vpcService, never()).deleteSubnet(any())
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `a cluster with nothing left in the VPC succeeds without touching it`() {
            whenever(vpcService.findClusterResourcesInVpc(vpcId, clusterId)).thenReturn(ClusterVpcResources())

            val result = service.teardownClusterInSuppliedVpc(vpcId, clusterId)

            assertThat(result.success).isTrue()
            verify(vpcService, never()).deleteVpc(any())
            verify(vpcService, never()).deleteRoutesToInternetGateway(any(), any())
        }
    }

    /**
     * `down <vpc-id>` with no cluster state cannot tell a VPC easy-db-lab created from one it did
     * not, so the VPC's own tags decide: an untagged VPC keeps its place and loses only the
     * resources that carry an easy-db-lab ClusterId tag.
     */
    @Nested
    inner class TeardownVpcByTags {
        private val vpcId = "vpc-by-tags"
        private val received = CopyOnWriteArrayList<Event>()

        @BeforeEach
        fun stubDiscovery() {
            eventBus.addListener(
                object : EventListener {
                    override fun onEvent(envelope: EventEnvelope) {
                        received += envelope.event
                    }

                    override fun close() = Unit
                },
            )
            whenever(vpcService.getVpcName(vpcId)).thenReturn("someone-elses-vpc")
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
        }

        @Test
        fun `a VPC with no easy-db-lab tag loses only its tagged resources and is kept and reported`() {
            whenever(vpcService.getVpcTags(vpcId)).thenReturn(mapOf("Name" to "someone-elses-vpc"))
            whenever(vpcService.findEasyDbLabResourcesInVpc(vpcId))
                .thenReturn(
                    ClusterVpcResources(
                        instanceIds = listOf("i-tagged"),
                        subnetIds = listOf("subnet-tagged"),
                        securityGroupIds = listOf("sg-tagged"),
                        internetGatewayId = "igw-tagged",
                        routeTableIds = listOf("rtb-tagged"),
                    ),
                )

            val result = service.teardownVpcByTags(vpcId)

            assertThat(result.success).isTrue()
            verify(vpcService).terminateInstances(listOf("i-tagged"))
            verify(vpcService).deleteSubnet("subnet-tagged")
            verify(vpcService).deleteSecurityGroup("sg-tagged")
            verify(vpcService).deleteInternetGateway("igw-tagged")
            verify(vpcService, never()).deleteVpc(any())
            verify(vpcService, never()).findInstancesInVpc(any())
            verify(vpcService, never()).findSubnetsInVpc(any())
            assertThat(received).contains(Event.Infra.VpcKept(vpcId))
        }

        @Test
        fun `a dry run on a VPC with no easy-db-lab tag previews the tagged resources as kept`() {
            whenever(vpcService.getVpcTags(vpcId)).thenReturn(emptyMap())
            whenever(vpcService.findEasyDbLabResourcesInVpc(vpcId))
                .thenReturn(ClusterVpcResources(instanceIds = listOf("i-tagged")))

            val previewed = service.teardownVpcByTags(vpcId, dryRun = true).resourcesDeleted.single()

            assertThat(previewed.ownsVpc).isFalse()
            assertThat(previewed.instanceIds).containsExactly("i-tagged")
            assertThat(previewed.summary()).contains("kept")
            verify(vpcService, never()).terminateInstances(any())
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `a VPC with only part of the easy-db-lab tags is kept`() {
            val partial =
                listOf(
                    mapOf(Constants.Vpc.LEGACY_TAG_KEY to Constants.Vpc.TAG_VALUE),
                    mapOf("ClusterId" to "cluster-a"),
                    mapOf(Constants.Vpc.LEGACY_TAG_KEY to "0", "ClusterId" to "cluster-a"),
                )
            whenever(vpcService.findEasyDbLabResourcesInVpc(vpcId)).thenReturn(ClusterVpcResources())

            partial.forEach { tags ->
                whenever(vpcService.getVpcTags(vpcId)).thenReturn(tags)

                assertThat(service.teardownVpcByTags(vpcId).success).describedAs("tags $tags").isTrue()
            }

            verify(vpcService, never()).deleteVpc(any())
            verify(vpcService, never()).findInstancesInVpc(any())
        }

        @Test
        fun `a dry run on a VPC easy-db-lab tagged previews the whole VPC and deletes nothing`() {
            whenever(vpcService.getVpcTags(vpcId))
                .thenReturn(mapOf(Constants.Vpc.LEGACY_TAG_KEY to Constants.Vpc.TAG_VALUE, "ClusterId" to "cluster-a"))
            setupEmptyResourcesFor(vpcId)

            val previewed = service.teardownVpcByTags(vpcId, dryRun = true).resourcesDeleted.single()

            assertThat(previewed.ownsVpc).isTrue()
            verify(vpcService, never()).deleteVpc(any())
            verify(vpcService, never()).terminateInstances(any())
        }

        @Test
        fun `a VPC easy-db-lab tagged is torn down whole, VPC included`() {
            whenever(vpcService.getVpcTags(vpcId))
                .thenReturn(mapOf(Constants.Vpc.LEGACY_TAG_KEY to Constants.Vpc.TAG_VALUE, "ClusterId" to "cluster-a"))
            setupEmptyResourcesFor(vpcId)
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(listOf("i-1"))

            val result = service.teardownVpcByTags(vpcId)

            assertThat(result.success).isTrue()
            verify(vpcService).terminateInstances(listOf("i-1"))
            verify(vpcService).deleteVpc(vpcId)
            verify(vpcService, never()).findEasyDbLabResourcesInVpc(any())
            assertThat(received).noneMatch { it is Event.Infra.VpcKept }
        }
    }

    @Nested
    inner class TeardownVpc {
        @Test
        fun `dryRun should not delete any resources`() {
            val vpcId = "vpc-12345"
            setupEmptyVpcMocks(vpcId)

            val result = service.teardownVpc(vpcId, dryRun = true)

            assertThat(result.success).isTrue()
            verify(vpcService, never()).terminateInstances(any())
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `should use default dryRun false when not specified`() {
            val vpcId = "vpc-12345"
            setupEmptyVpcMocks(vpcId)

            // Call without specifying dryRun to use default value (false)
            val result = service.teardownVpc(vpcId)

            assertThat(result.success).isTrue()
            // Default dryRun=false should result in actual deletion
            verify(vpcService).deleteVpc(vpcId)
        }

        @Test
        fun `should delete resources in correct order`() {
            val vpcId = "vpc-12345"
            val instanceIds = listOf("i-1")
            val subnetIds = listOf("subnet-1")
            val sgIds = listOf("sg-1")
            val igwId = "igw-1"

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(instanceIds)
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(subnetIds)
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(sgIds)
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(igwId)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isTrue()
            // Verify instances terminated (Phase 1)
            verify(vpcService).terminateInstances(instanceIds)
            verify(vpcService).waitForInstancesTerminated(instanceIds)
            // Verify ENI wait (Phase 2)
            verify(vpcService).waitForNetworkInterfacesCleared(vpcId)
            // Verify security groups cleaned up (Phase 3)
            verify(vpcService).revokeSecurityGroupRules("sg-1")
            verify(vpcService).deleteSecurityGroup("sg-1")
            // Verify subnets deleted
            verify(vpcService).deleteSubnet("subnet-1")
            // Verify IGW deleted
            verify(vpcService).detachInternetGateway(igwId, vpcId)
            verify(vpcService).deleteInternetGateway(igwId)
            // Verify VPC deleted
            verify(vpcService).deleteVpc(vpcId)
        }

        @Test
        fun `EMR failure should not prevent other Phase 1 tasks from running`() {
            val vpcId = "vpc-12345"
            val emrIds = listOf("j-123")
            val instanceIds = listOf("i-1")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(instanceIds)
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emrIds)
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(emrService.terminateClusters(emrIds))
                .thenThrow(SdkClientException.create("EMR termination failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isFalse()
            assertThat(result.errors).anyMatch { it.contains("EMR") }
            // EC2 instances should still be terminated (parallel execution)
            verify(vpcService).terminateInstances(instanceIds)
            // Phase 3 should NOT run because Phase 1 had a fatal failure
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `should stop on EC2 termination failure`() {
            val vpcId = "vpc-12345"
            val instanceIds = listOf("i-1")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(instanceIds)
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(vpcService.terminateInstances(instanceIds))
                .thenThrow(SdkClientException.create("Instance termination failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isFalse()
            assertThat(result.errors).anyMatch { it.contains("Instance") || it.contains("terminate") }
            // Should not proceed to delete VPC
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `should continue on non-critical resource failures`() {
            val vpcId = "vpc-12345"

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(listOf("sg-1"))
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            // Security group deletion fails - non-critical
            whenever(vpcService.deleteSecurityGroup("sg-1"))
                .thenThrow(SdkClientException.create("SG deletion failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            // Should still try to delete VPC
            verify(vpcService).deleteVpc(vpcId)
            // But result should indicate errors
            assertThat(result.errors).isNotEmpty()
        }

        @Test
        fun `should successfully terminate EMR clusters`() {
            val vpcId = "vpc-12345"
            val emrIds = listOf("j-123", "j-456")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emrIds)
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isTrue()
            verify(emrService).terminateClusters(emrIds)
            verify(emrService).waitForClustersTerminated(emrIds)
            verify(vpcService).deleteVpc(vpcId)
        }

        @Test
        fun `should successfully delete OpenSearch domains`() {
            val vpcId = "vpc-12345"
            val domains = listOf("test-os-1", "test-os-2")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(domains)

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isTrue()
            verify(openSearchService).deleteDomain("test-os-1")
            verify(openSearchService).deleteDomain("test-os-2")
            verify(openSearchService).waitForDomainDeleted("test-os-1")
            verify(openSearchService).waitForDomainDeleted("test-os-2")
            verify(vpcService).deleteVpc(vpcId)
        }

        @Test
        fun `should stop on OpenSearch deletion failure`() {
            val vpcId = "vpc-12345"
            val domains = listOf("test-os")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(domains)
            whenever(openSearchService.waitForDomainDeleted("test-os"))
                .thenThrow(SdkClientException.create("Timeout waiting for domain deletion"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isFalse()
            assertThat(result.errors).anyMatch { it.contains("OpenSearch") || it.contains("Timeout") }
        }

        @Test
        fun `should handle OpenSearch domain delete failure but continue waiting for others`() {
            val vpcId = "vpc-12345"
            val domains = listOf("test-os-1", "test-os-2")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(domains)
            // First domain delete fails
            whenever(openSearchService.deleteDomain("test-os-1"))
                .thenThrow(SdkClientException.create("Delete failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            // Should still try to delete second domain
            verify(openSearchService).deleteDomain("test-os-2")
            // Should only wait for the one that was successfully initiated
            verify(openSearchService).waitForDomainDeleted("test-os-2")
            verify(openSearchService, never()).waitForDomainDeleted("test-os-1")
        }

        @Test
        fun `should delete NAT gateways`() {
            val vpcId = "vpc-12345"
            val natIds = listOf("nat-1", "nat-2")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(natIds)
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isTrue()
            verify(vpcService).deleteNatGateway("nat-1")
            verify(vpcService).deleteNatGateway("nat-2")
            verify(vpcService).waitForNatGatewaysDeleted(natIds)
        }

        @Test
        fun `should continue on NAT gateway deletion failure`() {
            val vpcId = "vpc-12345"
            val natIds = listOf("nat-1")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(natIds)
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(vpcService.deleteNatGateway("nat-1"))
                .thenThrow(SdkClientException.create("NAT deletion failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            // Should still try to delete VPC (NAT failure is non-fatal)
            verify(vpcService).deleteVpc(vpcId)
            assertThat(result.errors).anyMatch { it.contains("NAT") }
        }

        @Test
        fun `should delete route tables`() {
            val vpcId = "vpc-12345"
            val rtbIds = listOf("rtb-1", "rtb-2")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(rtbIds)
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isTrue()
            verify(vpcService).deleteRouteTable("rtb-1")
            verify(vpcService).deleteRouteTable("rtb-2")
        }

        @Test
        fun `should continue on route table deletion failure`() {
            val vpcId = "vpc-12345"
            val rtbIds = listOf("rtb-1")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(rtbIds)
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(vpcService.deleteRouteTable("rtb-1"))
                .thenThrow(SdkClientException.create("Route table deletion failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            verify(vpcService).deleteVpc(vpcId)
            assertThat(result.errors).anyMatch { it.contains("route table") }
        }

        @Test
        fun `should continue on subnet deletion failure`() {
            val vpcId = "vpc-12345"

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(vpcService.deleteSubnet("subnet-1"))
                .thenThrow(SdkClientException.create("Subnet deletion failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            verify(vpcService).deleteVpc(vpcId)
            assertThat(result.errors).anyMatch { it.contains("subnet") }
        }

        @Test
        fun `should continue on internet gateway deletion failure`() {
            val vpcId = "vpc-12345"
            val igwId = "igw-1"

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(igwId)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(vpcService.detachInternetGateway(igwId, vpcId))
                .thenThrow(SdkClientException.create("IGW detach failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            verify(vpcService).deleteVpc(vpcId)
            assertThat(result.errors).anyMatch { it.contains("internet gateway") }
        }

        @Test
        fun `should record error on VPC deletion failure`() {
            val vpcId = "vpc-12345"

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(vpcService.deleteVpc(vpcId))
                .thenThrow(SdkClientException.create("VPC deletion failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isFalse()
            assertThat(result.errors).anyMatch { it.contains("VPC") }
        }

        @Test
        fun `should continue on security group revoke failure`() {
            val vpcId = "vpc-12345"

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(listOf("sg-1"))
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(vpcService.revokeSecurityGroupRules("sg-1"))
                .thenThrow(SdkClientException.create("Revoke failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            verify(vpcService).deleteVpc(vpcId)
            assertThat(result.errors).anyMatch { it.contains("revoke") || it.contains("security group") }
        }

        @Test
        fun `should handle VPC with null name`() {
            val vpcId = "vpc-12345"

            // VPC name is null
            whenever(vpcService.getVpcName(vpcId)).thenReturn(null)
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isTrue()
            verify(vpcService).deleteVpc(vpcId)
        }

        @Test
        fun `should catch unexpected exceptions during teardown`() {
            val vpcId = "vpc-12345"

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())

            // Use an EventBus with a listener that throws when it sees the "Tearing down" event
            // to trigger the outer catch block in executeVpcTeardown
            val throwingEventBus = EventBus()
            throwingEventBus.addListener(
                object : EventListener {
                    override fun onEvent(envelope: EventEnvelope) {
                        if (envelope.event.toDisplayString().startsWith("\nTearing down")) {
                            error("Unexpected event listener failure")
                        }
                    }

                    override fun close() = Unit
                },
            )
            val throwingService =
                AwsInfrastructureService(
                    vpcService = vpcService,
                    emrService = emrService,
                    openSearchService = openSearchService,
                    eventBus = throwingEventBus,
                )

            val result = throwingService.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isFalse()
            assertThat(result.errors).anyMatch { it.contains("Unexpected error") }
        }

        @Test
        fun `ENI wait timeout should be non-fatal`() {
            val vpcId = "vpc-12345"

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
            whenever(vpcService.waitForNetworkInterfacesCleared(vpcId))
                .thenThrow(SdkClientException.create("ENI timeout"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            // Should still try to delete VPC despite ENI timeout
            verify(vpcService).deleteVpc(vpcId)
            assertThat(result.errors).anyMatch { it.contains("network interfaces") }
        }

        @Test
        fun `should collect errors from multiple parallel Phase 1 failures`() {
            val vpcId = "vpc-12345"
            val emrIds = listOf("j-123")
            val instanceIds = listOf("i-1")
            val domains = listOf("test-os")

            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(instanceIds)
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emrIds)
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(domains)
            // All three critical Phase 1 tasks fail
            whenever(emrService.terminateClusters(emrIds))
                .thenThrow(SdkClientException.create("EMR failed"))
            whenever(vpcService.terminateInstances(instanceIds))
                .thenThrow(SdkClientException.create("EC2 failed"))
            whenever(openSearchService.deleteDomain("test-os"))
                .thenThrow(SdkClientException.create("OpenSearch failed"))

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isFalse()
            assertThat(result.errors).anyMatch { it.contains("EMR") }
            assertThat(result.errors).anyMatch { it.contains("EC2") || it.contains("terminate") || it.contains("instances") }
            assertThat(result.errors).anyMatch { it.contains("OpenSearch") }
        }
    }

    @Nested
    inner class TeardownAllTagged {
        /** VPCs from before the new marker carry only the legacy one, so `down --all` searches on it. */
        @Test
        fun `a VPC found by the legacy marker alone is previewed for teardown`() {
            whenever(vpcService.findVpcsByTag(Constants.Vpc.LEGACY_TAG_KEY, Constants.Vpc.TAG_VALUE)).thenReturn(listOf("vpc-old"))
            whenever(vpcService.findVpcsByTag(eq(Constants.Vpc.TAG_KEY), any())).thenReturn(emptyList())
            whenever(vpcService.getVpcName("vpc-old")).thenReturn("old-cluster")
            setupEmptyResourcesFor("vpc-old")

            val result = service.teardownAllTagged(dryRun = true)

            assertThat(result.resourcesDeleted.map { it.vpcId }).containsExactly("vpc-old")
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `should return success when no VPCs found`() {
            whenever(vpcService.findVpcsByTag(any(), any())).thenReturn(emptyList())

            val result = service.teardownAllTagged(dryRun = false)

            assertThat(result.success).isTrue()
            assertThat(result.resourcesDeleted).isEmpty()
        }

        @Test
        fun `should use default parameters when not specified`() {
            whenever(vpcService.findVpcsByTag(any(), any())).thenReturn(emptyList())

            // Call without specifying dryRun or includePackerVpc to use defaults
            val result = service.teardownAllTagged()

            assertThat(result.success).isTrue()
        }

        @Test
        fun `dryRun should discover resources but not delete anything`() {
            val vpcIds = listOf("vpc-1", "vpc-2")

            whenever(vpcService.findVpcsByTag(any(), any())).thenReturn(vpcIds)

            // Setup vpc-1
            whenever(vpcService.getVpcName("vpc-1")).thenReturn("test-cluster-1")
            setupEmptyResourcesFor("vpc-1")

            // Setup vpc-2
            whenever(vpcService.getVpcName("vpc-2")).thenReturn("test-cluster-2")
            setupEmptyResourcesFor("vpc-2")

            val result = service.teardownAllTagged(dryRun = true)

            assertThat(result.success).isTrue()
            assertThat(result.resourcesDeleted).hasSize(2)
            // Should NOT delete anything in dryRun mode
            verify(vpcService, never()).deleteVpc(any())
            verify(vpcService, never()).terminateInstances(any())
        }

        @Test
        fun `should collect errors from multiple VPC teardowns`() {
            val vpcIds = listOf("vpc-1", "vpc-2")

            whenever(vpcService.findVpcsByTag(any(), any())).thenReturn(vpcIds)

            // Setup vpc-1 with a VPC deletion error
            whenever(vpcService.getVpcName("vpc-1")).thenReturn("test-cluster-1")
            setupEmptyResourcesFor("vpc-1")
            whenever(vpcService.deleteVpc("vpc-1"))
                .thenThrow(SdkClientException.create("VPC-1 deletion failed"))

            // Setup vpc-2 with a VPC deletion error
            whenever(vpcService.getVpcName("vpc-2")).thenReturn("test-cluster-2")
            setupEmptyResourcesFor("vpc-2")
            whenever(vpcService.deleteVpc("vpc-2"))
                .thenThrow(SdkClientException.create("VPC-2 deletion failed"))

            val result = service.teardownAllTagged(dryRun = false)

            assertThat(result.success).isFalse()
            // Should have errors from both VPCs
            assertThat(result.errors).hasSize(2)
            assertThat(result.errors).anyMatch { it.contains("VPC-1") }
            assertThat(result.errors).anyMatch { it.contains("VPC-2") }
        }

        @Test
        fun `should find and teardown all tagged VPCs`() {
            val vpcIds = listOf("vpc-1", "vpc-2")

            whenever(vpcService.findVpcsByTag(any(), any())).thenReturn(vpcIds)

            // Setup vpc-1 as a normal cluster VPC
            whenever(vpcService.getVpcName("vpc-1")).thenReturn("test-cluster")
            setupEmptyResourcesFor("vpc-1")

            // Setup vpc-2 as another normal cluster VPC
            whenever(vpcService.getVpcName("vpc-2")).thenReturn("test-cluster-2")
            setupEmptyResourcesFor("vpc-2")

            val result = service.teardownAllTagged(dryRun = false)

            assertThat(result.success).isTrue()
            verify(vpcService).deleteVpc("vpc-1")
            verify(vpcService).deleteVpc("vpc-2")
        }

        @Test
        fun `should skip packer VPC unless includePackerVpc is true`() {
            val vpcIds = listOf("vpc-packer", "vpc-cluster")

            whenever(vpcService.findVpcsByTag(any(), any())).thenReturn(vpcIds)

            // Setup packer VPC
            whenever(vpcService.getVpcName("vpc-packer")).thenReturn(InfrastructureConfig.PACKER_VPC_NAME)
            setupEmptyResourcesFor("vpc-packer")

            // Setup normal cluster VPC
            whenever(vpcService.getVpcName("vpc-cluster")).thenReturn("test-cluster")
            setupEmptyResourcesFor("vpc-cluster")

            val result = service.teardownAllTagged(dryRun = false, includePackerVpc = false)

            assertThat(result.success).isTrue()
            // Packer VPC should be skipped
            verify(vpcService, never()).deleteVpc("vpc-packer")
            // Cluster VPC should be deleted
            verify(vpcService).deleteVpc("vpc-cluster")
        }

        @Test
        fun `should include packer VPC when includePackerVpc is true`() {
            val vpcIds = listOf("vpc-packer")

            whenever(vpcService.findVpcsByTag(any(), any())).thenReturn(vpcIds)

            // Setup packer VPC
            whenever(vpcService.getVpcName("vpc-packer")).thenReturn(InfrastructureConfig.PACKER_VPC_NAME)
            setupEmptyResourcesFor("vpc-packer")

            val result = service.teardownAllTagged(dryRun = false, includePackerVpc = true)

            assertThat(result.success).isTrue()
            verify(vpcService).deleteVpc("vpc-packer")
        }
    }

    @Nested
    inner class TeardownPackerInfrastructure {
        @Test
        fun `should find and teardown packer VPC`() {
            val packerVpcId = "vpc-packer"

            whenever(vpcService.findVpcByName(InfrastructureConfig.PACKER_VPC_NAME))
                .thenReturn(packerVpcId)
            whenever(vpcService.getVpcName(packerVpcId)).thenReturn(InfrastructureConfig.PACKER_VPC_NAME)
            setupEmptyResourcesFor(packerVpcId)

            val result = service.teardownPackerInfrastructure(dryRun = false)

            assertThat(result.success).isTrue()
            verify(vpcService).deleteVpc(packerVpcId)
        }

        @Test
        fun `should use default dryRun false when not specified`() {
            val packerVpcId = "vpc-packer"

            whenever(vpcService.findVpcByName(InfrastructureConfig.PACKER_VPC_NAME))
                .thenReturn(packerVpcId)
            whenever(vpcService.getVpcName(packerVpcId)).thenReturn(InfrastructureConfig.PACKER_VPC_NAME)
            setupEmptyResourcesFor(packerVpcId)

            // Call without specifying dryRun to use default (false)
            val result = service.teardownPackerInfrastructure()

            assertThat(result.success).isTrue()
            verify(vpcService).deleteVpc(packerVpcId)
        }

        @Test
        fun `should return success when no packer VPC exists`() {
            whenever(vpcService.findVpcByName(InfrastructureConfig.PACKER_VPC_NAME))
                .thenReturn(null)

            val result = service.teardownPackerInfrastructure(dryRun = false)

            assertThat(result.success).isTrue()
            assertThat(result.resourcesDeleted).isEmpty()
            verify(vpcService, never()).deleteVpc(any())
        }

        @Test
        fun `dryRun should discover packer VPC resources but not delete anything`() {
            val packerVpcId = "vpc-packer"

            whenever(vpcService.findVpcByName(InfrastructureConfig.PACKER_VPC_NAME))
                .thenReturn(packerVpcId)
            whenever(vpcService.getVpcName(packerVpcId)).thenReturn(InfrastructureConfig.PACKER_VPC_NAME)
            setupEmptyResourcesFor(packerVpcId)

            val result = service.teardownPackerInfrastructure(dryRun = true)

            assertThat(result.success).isTrue()
            assertThat(result.resourcesDeleted).hasSize(1)
            // Should NOT delete anything in dryRun mode
            verify(vpcService, never()).deleteVpc(any())
        }
    }

    @Nested
    inner class EnsureReusableInfrastructure {
        @Test
        fun `an existing VPC gets its subnet in the requested availability zone`() {
            val vpcId = "vpc-packer"
            val packer = InfrastructureConfig.forPacker(sshPort = 22, sshCidr = "203.0.113.10/32")
            val config = packer.copy(subnets = packer.subnets.map { it.copy(availabilityZone = "us-east-1b") })
            whenever(vpcService.findVpcByName(InfrastructureConfig.PACKER_VPC_NAME)).thenReturn(vpcId)
            whenever(vpcService.findOrCreateInternetGateway(any(), any(), any())).thenReturn("igw-1")
            whenever(vpcService.findOrCreateSubnet(any(), any(), any(), any(), any())).thenReturn("subnet-1")
            whenever(vpcService.findOrCreateSecurityGroup(any(), any(), any(), any())).thenReturn("sg-1")
            whenever(vpcService.authorizeSecurityGroupIngress(any(), any(), any(), any(), any())).thenReturn(IngressAuthorization.ADDED)

            val infrastructure = service.ensureReusableInfrastructure(config)

            verify(vpcService).findOrCreateSubnet(eq(vpcId), any(), any(), any(), eq("us-east-1b"))
            assertThat(infrastructure.subnetIds).containsExactly("subnet-1")
        }

        @Test
        fun `a reused VPC and the resources found in it are given both marker tags`() {
            whenever(vpcService.findVpcByName(InfrastructureConfig.PACKER_VPC_NAME)).thenReturn("vpc-packer")
            whenever(vpcService.findOrCreateInternetGateway(any(), any(), any())).thenReturn("igw-1")
            whenever(vpcService.findOrCreateSubnet(any(), any(), any(), any(), anyOrNull())).thenReturn("subnet-1")
            whenever(vpcService.findOrCreateSecurityGroup(any(), any(), any(), any())).thenReturn("sg-1")
            whenever(vpcService.authorizeSecurityGroupIngress(any(), any(), any(), any(), any())).thenReturn(IngressAuthorization.ADDED)

            service.ensurePackerInfrastructure(22, "203.0.113.10/32")

            val ids = argumentCaptor<List<String>>()
            val tags = argumentCaptor<Map<String, String>>()
            verify(vpcService).addTags(ids.capture(), tags.capture())
            assertThat(ids.firstValue).containsExactlyInAnyOrder("vpc-packer", "igw-1", "subnet-1", "sg-1")
            assertThat(tags.firstValue).containsExactlyInAnyOrderEntriesOf(
                mapOf(Constants.Vpc.LEGACY_TAG_KEY to Constants.Vpc.TAG_VALUE, Constants.Vpc.TAG_KEY to Constants.Vpc.TAG_VALUE),
            )
        }
    }

    @Nested
    inner class SetupVpcNetworking {
        private val securityGroupId = "sg-cluster"
        private val vpcCidr = "10.42.0.0/16"

        private val networkingConfig =
            VpcNetworkingConfig(
                vpcId = "vpc-1",
                clusterName = "test",
                clusterId = "id-1",
                region = "us-west-2",
                availabilityZones = listOf("a"),
                isOpen = false,
                vpcCidr = vpcCidr,
            )

        @BeforeEach
        fun stubNetworking() {
            whenever(vpcService.findOrCreateSubnet(any(), any(), any(), any(), any())).thenReturn("subnet-1")
            whenever(vpcService.findOrCreateInternetGateway(any(), any(), any())).thenReturn("igw-1")
            whenever(vpcService.findOrCreateSecurityGroup(any(), any(), any(), any())).thenReturn(securityGroupId)
            whenever(vpcService.authorizeSecurityGroupIngress(any(), any(), any(), any(), any()))
                .thenReturn(IngressAuthorization.ADDED)
        }

        @Test
        fun `reports each rule it adds once, with the same port descriptions as before`() {
            val events = recordEvents()

            service.setupVpcNetworking(networkingConfig) { "203.0.113.7" }

            assertThat(events.ruleConfiguredLines()).containsExactly(
                "Configured security group ingress rule for port 22",
                "Configured security group ingress rule for ports 0-65535",
                "Configured security group ingress rule for ports 0-65535",
                "Configured security group ingress rule for all ICMP types",
            )
        }

        @Test
        fun `reports nothing for a rule the security group already has`() {
            whenever(vpcService.authorizeSecurityGroupIngress(eq(securityGroupId), eq(22), eq(22), any(), any()))
                .thenReturn(IngressAuthorization.ALREADY_PRESENT)
            val events = recordEvents()

            service.setupVpcNetworking(networkingConfig) { "203.0.113.7" }

            assertThat(events.ruleConfiguredLines()).doesNotContain("Configured security group ingress rule for port 22")
            assertThat(events.ruleConfiguredLines()).hasSize(3)
        }

        @Test
        fun `the subnets carry both marker tags and the cluster id`() {
            service.setupVpcNetworking(networkingConfig) { "203.0.113.7" }

            val tags = argumentCaptor<Map<String, String>>()
            verify(vpcService).findOrCreateSubnet(any(), any(), any(), tags.capture(), any())
            assertThat(tags.firstValue)
                .containsEntry(Constants.Vpc.LEGACY_TAG_KEY, Constants.Vpc.TAG_VALUE)
                .containsEntry(Constants.Vpc.TAG_KEY, Constants.Vpc.TAG_VALUE)
                .containsEntry(Constants.Vpc.CLUSTER_ID_TAG_KEY, "id-1")
        }

        @Test
        fun `security group allows ICMP of every type from within the VPC`() {
            service.setupVpcNetworking(networkingConfig) { "203.0.113.7" }

            val protocols = argumentCaptor<String>()
            val fromPorts = argumentCaptor<Int>()
            val toPorts = argumentCaptor<Int>()
            val cidrs = argumentCaptor<String>()
            verify(vpcService, atLeastOnce()).authorizeSecurityGroupIngress(
                eq(securityGroupId),
                fromPorts.capture(),
                toPorts.capture(),
                cidrs.capture(),
                protocols.capture(),
            )
            val rules =
                protocols.allValues.indices.map { i ->
                    listOf(protocols.allValues[i], fromPorts.allValues[i], toPorts.allValues[i], cidrs.allValues[i])
                }

            assertThat(rules).contains(listOf("icmp", -1, -1, vpcCidr))
        }
    }

    @Nested
    inner class ReusableInfrastructureRules {
        private val packerSgId = "sg-packer"

        @BeforeEach
        fun stubExistingPackerVpc() {
            whenever(vpcService.findVpcByName(any())).thenReturn("vpc-packer")
            whenever(vpcService.findOrCreateInternetGateway(any(), any(), any())).thenReturn("igw-1")
            whenever(vpcService.findOrCreateSubnet(any(), any(), any(), any(), anyOrNull())).thenReturn("subnet-1")
            whenever(vpcService.findOrCreateSecurityGroup(any(), any(), any(), any())).thenReturn(packerSgId)
        }

        @Test
        fun `the Packer path reports its SSH rule when it adds it`() {
            whenever(vpcService.authorizeSecurityGroupIngress(any(), any(), any(), any(), any()))
                .thenReturn(IngressAuthorization.ADDED)
            val events = recordEvents()

            service.ensurePackerInfrastructure(22, "203.0.113.7/32")

            assertThat(events.ruleConfiguredLines()).containsExactly("Configured security group ingress rule for port 22")
        }

        @Test
        fun `the Packer path reports nothing when its SSH rule is already there`() {
            whenever(vpcService.authorizeSecurityGroupIngress(any(), any(), any(), any(), any()))
                .thenReturn(IngressAuthorization.ALREADY_PRESENT)
            val events = recordEvents()

            service.ensurePackerInfrastructure(22, "203.0.113.7/32")

            assertThat(events.ruleConfiguredLines()).isEmpty()
        }

        @Test
        fun `a new VPC reports a TCP range rule as a port range`() {
            whenever(vpcService.findVpcByName(any())).thenReturn(null)
            whenever(vpcService.createVpc(any(), any(), any())).thenReturn("vpc-new")
            whenever(vpcService.authorizeSecurityGroupIngress(any(), any(), any(), any(), any()))
                .thenReturn(IngressAuthorization.ADDED)
            val config =
                InfrastructureConfig
                    .forPacker(22, "203.0.113.7/32")
                    .copy(securityGroupRules = listOf(SecurityGroupRule(9000, 9100, "10.0.0.0/16")))
            val events = recordEvents()

            service.ensureReusableInfrastructure(config)

            assertThat(events.ruleConfiguredLines()).containsExactly("Configured security group ingress rule for ports 9000-9100")
        }
    }

    // Helper methods

    private fun recordEvents(): List<Event> {
        val events = CopyOnWriteArrayList<Event>()
        eventBus.addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    events.add(envelope.event)
                }

                override fun close() = Unit
            },
        )
        return events
    }

    private fun List<Event>.ruleConfiguredLines(): List<String> =
        filterIsInstance<Event.Infra.SecurityGroupRuleConfigured>().map { it.toDisplayString() }

    private fun setupEmptyVpcMocks(vpcId: String) {
        whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
        setupEmptyResourcesFor(vpcId)
    }

    private fun setupEmptyResourcesFor(vpcId: String) {
        whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(emptyList())
        whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(emptyList())
        whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
        whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
        whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
        whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
        whenever(emrService.findClustersInVpc(eq(vpcId), any())).thenReturn(emptyList())
        whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
    }

    /**
     * Each teardown step handles the failures AWS calls and waiters really throw: an SDK error,
     * a poll that timed out, and a waiter that gave up through `error()`.  Any other exception is a
     * defect and must not be swallowed into the error list.
     */
    @Nested
    inner class StepFailureTypes {
        private val vpcId = "vpc-types"

        @BeforeEach
        fun stubDiscovery() {
            whenever(vpcService.getVpcName(vpcId)).thenReturn("test-vpc")
            whenever(vpcService.findInstancesInVpc(vpcId)).thenReturn(listOf("i-1"))
            whenever(vpcService.findSubnetsInVpc(vpcId)).thenReturn(listOf("subnet-1"))
            whenever(vpcService.findSecurityGroupsInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findNatGatewaysInVpc(vpcId)).thenReturn(emptyList())
            whenever(vpcService.findInternetGatewayByVpc(vpcId)).thenReturn(null)
            whenever(vpcService.findRouteTablesInVpc(vpcId)).thenReturn(emptyList())
            whenever(emrService.findClustersInVpc(any(), any())).thenReturn(emptyList())
            whenever(openSearchService.findDomainsInVpc(any())).thenReturn(emptyList())
        }

        @ParameterizedTest
        @MethodSource("com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureServiceTest#handledFailures")
        fun `a failed instance wait is reported and stops teardown before the networking phase`(failure: Exception) {
            doAnswer { throw failure }.whenever(vpcService).waitForInstancesTerminated(any(), any())

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.success).isFalse()
            assertThat(result.errors).anyMatch { it.contains("Failed to terminate instances") }
            verify(vpcService, never()).deleteVpc(any())
        }

        @ParameterizedTest
        @MethodSource("com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureServiceTest#handledFailures")
        fun `a failed subnet delete is reported and the VPC delete is still attempted`(failure: Exception) {
            doAnswer { throw failure }.whenever(vpcService).deleteSubnet("subnet-1")

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.errors).anyMatch { it.contains("Failed to delete subnet subnet-1") }
            verify(vpcService).deleteVpc(vpcId)
        }

        @ParameterizedTest
        @MethodSource("com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureServiceTest#handledFailures")
        fun `a network interface wait that fails is reported and teardown goes on`(failure: Exception) {
            doAnswer { throw failure }.whenever(vpcService).waitForNetworkInterfacesCleared(vpcId)

            val result = service.teardownVpc(vpcId, dryRun = false)

            assertThat(result.errors).anyMatch { it.contains("network interfaces") }
            verify(vpcService).deleteVpc(vpcId)
        }

        @Test
        fun `an unrelated exception from a networking step is not swallowed`() {
            whenever(vpcService.deleteSubnet("subnet-1")).thenThrow(IllegalArgumentException("a defect"))

            assertThatThrownBy { service.teardownVpc(vpcId, dryRun = false) }
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage("a defect")
        }

        @Test
        fun `an unrelated exception from a parallel step is not swallowed`() {
            whenever(vpcService.terminateInstances(any())).thenThrow(IllegalArgumentException("a defect"))

            assertThatThrownBy { service.teardownVpc(vpcId, dryRun = false) }
                .hasRootCauseInstanceOf(IllegalArgumentException::class.java)
        }
    }

    companion object {
        /** The failure types a teardown step handles. */
        @JvmStatic
        fun handledFailures(): List<Exception> =
            listOf(
                SdkClientException.create("sdk failure"),
                AwsTimeoutException("poll timed out"),
                IllegalStateException("waiter gave up"),
            )
    }
}
