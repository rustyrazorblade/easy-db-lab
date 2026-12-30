package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.network.CidrBlock
import com.rustyrazorblade.easydblab.providers.aws.Cidr
import com.rustyrazorblade.easydblab.providers.aws.IngressAuthorization
import com.rustyrazorblade.easydblab.providers.aws.SecurityGroupRule
import com.rustyrazorblade.easydblab.providers.aws.VpcId
import com.rustyrazorblade.easydblab.providers.aws.VpcInfrastructure
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.providers.aws.withVpcAutoCidrRetry
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.random.Random

/**
 * What [ClusterVpc.ensure] builds: one cluster's VPC and the network inside it.
 *
 * @property clusterName names the VPC and every resource in it
 * @property clusterId the value of the cluster id tag on every resource
 * @property recordedVpcId the VPC a previous run recorded (or the user supplied); it is resumed, never created again
 * @property cidr the VPC's block; null picks a random unused `10.X.0.0/16`, or reads a recorded VPC's own
 * @property region the region the [zones] are letters of
 * @property zones the zone letters, one subnet each
 * @property tags the caller's tags, first on every resource, so none of them can replace a marker or the cluster id
 * @property fixedTags tags applied last, to a new VPC only, so no tag in [tags] can override them
 * @property isOpen SSH from anywhere, rather than from this machine's address only
 * @property sshIngress whether the security group gets the SSH rule
 * @property dnsHostnames whether the VPC gets DNS support and DNS hostnames turned on. This edits
 *   the VPC itself, so a caller never sets it for a VPC the user supplied.
 */
data class ClusterVpcRequest(
    val clusterName: String,
    val clusterId: String,
    val recordedVpcId: VpcId?,
    val cidr: Cidr?,
    val region: String,
    val zones: List<String>,
    val tags: Map<String, String> = emptyMap(),
    val fixedTags: Map<String, String> = emptyMap(),
    val isOpen: Boolean = false,
    val sshIngress: Boolean = true,
    val dnsHostnames: Boolean = false,
)

/**
 * One cluster's VPC: resumes the recorded VPC or creates one, then makes sure its subnets,
 * internet gateway, route tables and security group exist.
 *
 * It exists so every AWS target that runs a cluster in its own VPC shares one path, with the same
 * tags, the same CIDR choice and the same resume rule. The caller keeps its own state: it is told
 * the VPC and its CIDR through `record`, straight after the VPC is made and before any subnet, so
 * an interrupted run resumes that VPC instead of leaking it and making a second one.
 *
 * @param externalIp this machine's public address, for the SSH rule of a cluster that is not open
 * @param random picks the CIDR when none is given; tests pass a seeded one
 */
class ClusterVpc(
    private val vpcService: VpcService,
    private val eventBus: EventBus,
    private val externalIp: () -> String,
    private val random: Random = Random.Default,
) {
    private companion object {
        private val log = KotlinLogging.logger {}
    }

    /**
     * Resumes or creates the VPC [request] names, then its network.
     *
     * A CIDR in the request is used as-is. Without one, a new VPC is created on a random unused
     * block, retried on another block when the create fails. A recorded VPC with no CIDR is a run
     * interrupted between creating the VPC and recording its CIDR; the VPC's own CIDR is read from
     * AWS and recorded, so subnets use the block the VPC actually has.
     *
     * @param record saves the VPC id and its CIDR; called only when either is new
     */
    fun ensure(
        request: ClusterVpcRequest,
        record: (VpcId, Cidr) -> Unit,
    ): VpcInfrastructure {
        val (vpcId, cidr) = resolveVpc(request, record)
        if (request.dnsHostnames) vpcService.enableDnsAttributes(vpcId)
        return setupNetworking(request, vpcId, cidr)
    }

    private fun resolveVpc(
        request: ClusterVpcRequest,
        record: (VpcId, Cidr) -> Unit,
    ): Pair<VpcId, Cidr> {
        val recorded = request.recordedVpcId
        val cidr = request.cidr
        return when {
            recorded != null -> {
                val recordedCidr = cidr ?: (vpcService.getVpcCidr(recorded) ?: vpcNotFound(recorded)).also { record(recorded, it) }
                validate(recorded) to recordedCidr
            }
            cidr != null -> createVpc(request, cidr, record) to cidr
            else -> createVpcOnRandomCidr(request, record)
        }
    }

    private fun validate(vpcId: VpcId): VpcId {
        val vpcName = vpcService.getVpcName(vpcId) ?: vpcNotFound(vpcId)
        log.info { "Using existing VPC: $vpcId ($vpcName)" }
        return vpcId
    }

    private fun vpcNotFound(vpcId: VpcId): Nothing =
        error(
            "VPC $vpcId not found in AWS. It may have been deleted. " +
                "Please run 'easy-db-lab clean' and 'easy-db-lab init' to recreate.",
        )

    /**
     * Creates the VPC on a random unused `10.X.0.0/16`. If creation fails, a new random block is
     * chosen, excluding every block already tried, up to [Constants.Vpc.CIDR_AUTO_SELECT_MAX_ATTEMPTS]
     * attempts. Only a block a VPC was made on is recorded.
     */
    private fun createVpcOnRandomCidr(
        request: ClusterVpcRequest,
        record: (VpcId, Cidr) -> Unit,
    ): Pair<VpcId, Cidr> {
        val attempted = mutableListOf<String>()
        return withVpcAutoCidrRetry {
            val cidr = autoSelectCidr(excluded = attempted)
            attempted += cidr
            createVpc(request, cidr, record) to cidr
        }
    }

    private fun autoSelectCidr(excluded: List<String>): String {
        val selected = CidrBlock.selectAvailable(vpcService.listAllVpcCidrs() + excluded, random)
        eventBus.emit(Event.Setup.AutoSelectedCidr(selected.value))
        return selected.value
    }

    private fun createVpc(
        request: ClusterVpcRequest,
        cidr: Cidr,
        record: (VpcId, Cidr) -> Unit,
    ): VpcId {
        eventBus.emit(Event.Provision.VpcCreating(request.clusterName))
        val vpcId = vpcService.createVpc(request.clusterName, cidr, baseTags(request) + request.fixedTags)
        eventBus.emit(Event.Provision.VpcCreated(vpcId))
        record(vpcId, cidr)
        return vpcId
    }

    /** The caller's tags first, so none of them can replace a marker tag or the cluster id. */
    private fun baseTags(request: ClusterVpcRequest): Map<String, String> =
        request.tags + Constants.Vpc.MARKER_TAGS + (Constants.Vpc.CLUSTER_ID_TAG_KEY to request.clusterId)

    /**
     * The subnets (one per zone), the internet gateway, a route table for each subnet, and the
     * security group with its rules, each found by name or created.
     */
    private fun setupNetworking(
        request: ClusterVpcRequest,
        vpcId: VpcId,
        cidr: Cidr,
    ): VpcInfrastructure {
        log.info { "Setting up VPC networking for cluster: ${request.clusterName}" }
        eventBus.emit(Event.Infra.VpcNetworkingSetup(request.clusterName))

        val tags = baseTags(request)
        val cidrBlock = CidrBlock(cidr)
        val subnetIds =
            request.zones.map { request.region + it }.mapIndexed { index, az ->
                vpcService.findOrCreateSubnet(
                    vpcId = vpcId,
                    name = "${request.clusterName}-subnet-$index",
                    cidr = cidrBlock.subnetCidr(index),
                    tags = tags,
                    availabilityZone = az,
                )
            }
        val igwId = vpcService.findOrCreateInternetGateway(vpcId = vpcId, name = "${request.clusterName}-igw", tags = tags)
        subnetIds.forEach { subnetId -> vpcService.ensureRouteTable(vpcId, subnetId, igwId, tags) }
        val securityGroupId =
            vpcService.findOrCreateSecurityGroup(
                vpcId = vpcId,
                name = "${request.clusterName}-sg",
                description = "Security group for easy-db-lab cluster ${request.clusterName}",
                tags = tags,
            )
        authorizeClusterRules(request, securityGroupId, cidr)

        log.info { "VPC networking ready: Subnets=${subnetIds.size}, SG=$securityGroupId, IGW=$igwId" }
        eventBus.emit(Event.Infra.VpcNetworkingReady(request.clusterName))
        return VpcInfrastructure(vpcId, subnetIds, securityGroupId, igwId)
    }

    /**
     * The cluster security group's rules: SSH when [ClusterVpcRequest.sshIngress] (from anywhere
     * when open, else from this machine), and all traffic from within the VPC.
     */
    private fun authorizeClusterRules(
        request: ClusterVpcRequest,
        securityGroupId: String,
        vpcCidr: String,
    ) {
        val rules =
            buildList {
                if (request.sshIngress) {
                    val sshCidr = if (request.isOpen) "0.0.0.0/0" else "${externalIp()}/32"
                    add(SecurityGroupRule(Constants.Network.SSH_PORT, Constants.Network.SSH_PORT, sshCidr))
                }
                // All traffic within the VPC (for database communication), both TCP and UDP.
                add(SecurityGroupRule(Constants.Network.MIN_PORT, Constants.Network.MAX_PORT, vpcCidr, "tcp"))
                add(SecurityGroupRule(Constants.Network.MIN_PORT, Constants.Network.MAX_PORT, vpcCidr, "udp"))
                // ICMP (all types/codes) within the VPC: ping between nodes and pods, and Cilium's
                // health checker, which probes every node with ICMP echo.
                add(
                    SecurityGroupRule(
                        Constants.Network.ALL_ICMP_TYPES,
                        Constants.Network.ALL_ICMP_TYPES,
                        vpcCidr,
                        Constants.Network.ICMP_PROTOCOL,
                    ),
                )
            }
        rules.forEach { vpcService.authorizeIngressReported(eventBus, securityGroupId, it) }
    }
}

/**
 * Adds [rule] to [securityGroupId] and reports it on [eventBus] once, only when it was added. The
 * provider emits no event, so `ingress allow` can report its own rules with its own events.
 */
fun VpcService.authorizeIngressReported(
    eventBus: EventBus,
    securityGroupId: String,
    rule: SecurityGroupRule,
) {
    when (authorizeSecurityGroupIngress(securityGroupId, rule.fromPort, rule.toPort, rule.cidr, rule.protocol)) {
        IngressAuthorization.ADDED ->
            eventBus.emit(Event.Infra.SecurityGroupRuleConfigured(describeIngressPorts(rule.fromPort, rule.toPort, rule.protocol)))
        IngressAuthorization.ALREADY_PRESENT -> Unit
    }
}
