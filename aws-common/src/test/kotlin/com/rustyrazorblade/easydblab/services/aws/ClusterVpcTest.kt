package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.providers.aws.IngressAuthorization
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The network [ClusterVpc] builds in a recorded VPC: which security group rules it adds and
 * reports, and the tags on the subnets. The VPC create and resume paths run against LocalStack in
 * `ClusterVpcIntegrationTest`, and the CIDR choice through `up` in root's `UpVpcCidrTest`.
 */
class ClusterVpcTest {
    private val securityGroupId = "sg-cluster"
    private val vpcCidr = "10.42.0.0/16"
    private val eventBus = EventBus()
    private val vpcService: VpcService = mock()
    private val clusterVpc = ClusterVpc(vpcService, eventBus, externalIp = { "203.0.113.7" })

    private val request =
        ClusterVpcRequest(
            clusterName = "test",
            clusterId = "id-1",
            recordedVpcId = "vpc-1",
            cidr = vpcCidr,
            region = "us-west-2",
            zones = listOf("a"),
        )

    @BeforeEach
    fun stubNetworking() {
        whenever(vpcService.getVpcName("vpc-1")).thenReturn("test")
        whenever(vpcService.findOrCreateSubnet(any(), any(), any(), any(), any())).thenReturn("subnet-1")
        whenever(vpcService.findOrCreateInternetGateway(any(), any(), any())).thenReturn("igw-1")
        whenever(vpcService.findOrCreateSecurityGroup(any(), any(), any(), any())).thenReturn(securityGroupId)
        whenever(vpcService.authorizeSecurityGroupIngress(any(), any(), any(), any(), any()))
            .thenReturn(IngressAuthorization.ADDED)
    }

    @Test
    fun `reports each rule it adds once, with the same port descriptions as before`() {
        val events = recordEvents()

        clusterVpc.ensure(request) { _, _ -> }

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

        clusterVpc.ensure(request) { _, _ -> }

        assertThat(events.ruleConfiguredLines()).doesNotContain("Configured security group ingress rule for port 22")
        assertThat(events.ruleConfiguredLines()).hasSize(3)
    }

    @Test
    fun `the subnets carry both marker tags and the cluster id`() {
        clusterVpc.ensure(request) { _, _ -> }

        val tags = argumentCaptor<Map<String, String>>()
        verify(vpcService).findOrCreateSubnet(any(), any(), any(), tags.capture(), any())
        assertThat(tags.firstValue)
            .containsEntry(Constants.Vpc.LEGACY_TAG_KEY, Constants.Vpc.TAG_VALUE)
            .containsEntry(Constants.Vpc.TAG_KEY, Constants.Vpc.TAG_VALUE)
            .containsEntry(Constants.Vpc.CLUSTER_ID_TAG_KEY, "id-1")
    }

    @Test
    fun `security group allows ICMP of every type from within the VPC, and SSH from this machine`() {
        clusterVpc.ensure(request) { _, _ -> }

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

        assertThat(rules).contains(listOf("icmp", -1, -1, vpcCidr), listOf("tcp", 22, 22, "203.0.113.7/32"))
    }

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
}
