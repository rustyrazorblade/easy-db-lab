package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInfrastructure
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInitConfig
import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import com.rustyrazorblade.easydblab.configuration.eks.EksEndpointAccess
import com.rustyrazorblade.easydblab.configuration.eks.EksNames
import com.rustyrazorblade.easydblab.configuration.eks.EksNetworkIds
import com.rustyrazorblade.easydblab.configuration.eks.eks
import com.rustyrazorblade.easydblab.configuration.eks.eksInfrastructure
import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodegroupSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodes
import com.rustyrazorblade.easydblab.providers.aws.eks.EksRoleSpec
import com.rustyrazorblade.easydblab.services.aws.ClusterVpcRequest
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterAccess
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterProvisioning
import com.rustyrazorblade.easydblab.services.lifecycle.ManagedInitRequest
import com.rustyrazorblade.easydblab.services.lifecycle.ManagedInitSettings

/**
 * `init` and `up` for an EKS cluster.
 *
 * `up` records every resource name before it makes anything, so a `down` after any failure finds
 * them all. Each step then looks its resource up first and makes it only when it is missing, so a
 * second `up` resumes where the first stopped: the roles, the launch template, the VPC, the cluster
 * with its public endpoint and the caller's access entry, then the node group.
 */
class EksClusterProvisioning(
    partsOf: () -> EksLifecycleParts,
) : ClusterProvisioning {
    /** Builds it on [parts] at once. */
    constructor(parts: EksLifecycleParts) : this({ parts })

    private val parts: EksLifecycleParts by lazy(partsOf)

    private companion object {
        /** A cluster id of the right length, for the name check `init` runs before the state has an id. */
        const val ID_PLACEHOLDER = "00000000"
    }

    private val cluster by lazy { EksClusterSteps(parts) }

    override fun initSettings(request: ManagedInitRequest): ManagedInitSettings {
        EksNames.problem(request.name, ID_PLACEHOLDER)?.let { throw IllegalArgumentException(it) }
        val zones = request.zones.ifEmpty { EksConstants.DEFAULT_ZONES }
        require(zones.size >= EksConstants.MIN_ZONES) {
            "EKS needs subnets in at least ${EksConstants.MIN_ZONES} zones, and --azs names ${zones.size}: " +
                "give at least ${EksConstants.MIN_ZONES} zone letters, for example --azs a,b."
        }
        val arch = parts.settings.architecture(request.instanceType)
        val amiType =
            when (arch) {
                Arch.AMD64 -> EksConstants.AMI_TYPE_X86
                Arch.ARM64 -> EksConstants.AMI_TYPE_ARM
            }
        return ManagedInitSettings(
            target =
                AwsEksInitConfig(
                    instanceType = request.instanceType,
                    nodeCount = request.nodeCount,
                    amiType = amiType,
                    zones = zones,
                    endpointAccess = endpointAccess(request.open),
                    tags = request.tags,
                ),
            arch = arch,
        )
    }

    override fun provision(): ClusterAccess =
        parts.permissions.mapped {
            val state = parts.stateManager.load()
            val initConfig = state.initConfig ?: error("The cluster state holds no init settings: run 'init' first.")
            val init = initConfig.eks ?: error("The cluster state holds no EKS init settings: run 'init' first.")
            val names = recordNames(state, initConfig.name)
            val tags = tagsFor(state, init)
            val clusterRoleArn =
                parts.aws.roles.ensure(
                    EksRoleSpec(names.clusterRoleName, AWSPolicy.Trust.EKSService, EksConstants.CLUSTER_ROLE_POLICIES, tags),
                )
            val nodeRoleArn =
                parts.aws.roles.ensure(EksRoleSpec(names.nodeRoleName, AWSPolicy.Trust.EC2Service, EksConstants.NODE_ROLE_POLICIES, tags))
            parts.aws.templates.ensure(names.launchTemplateName, tags)
            val network = ensureNetwork(state, init, names)
            val clusterName = names.clusterName
            val cidrs = publicAccessCidrs(init)
            val spec = EksClusterSpec(clusterName, clusterRoleArn, network.subnetIds, listOf(network.securityGroupId), cidrs, tags)
            val active = cluster.ensureCluster(spec)
            cluster.ensureEndpoint(active, spec.publicAccessCidrs)
            cluster.ensureAccessEntry(clusterName)
            cluster.ensureNodegroup(
                EksNodegroupSpec(
                    clusterName = clusterName,
                    name = names.nodeGroupName,
                    nodes = EksNodes(init.nodeCount, init.instanceType, init.amiType),
                    subnetIds = network.subnetIds,
                    nodeRoleArn = nodeRoleArn,
                    launchTemplateName = names.launchTemplateName,
                    tags = tags,
                ),
            )
            parts.record { it.copy(kubernetesVersion = active.version) }
            ClusterAccess(
                endpoint = active.endpoint ?: error("EKS reports no endpoint for the active cluster $clusterName"),
                caData = active.caData ?: error("EKS reports no certificate authority for the active cluster $clusterName"),
                bootstrapToken = { parts.settings.token(clusterName) },
                nodeCount = init.nodeCount,
                allowedCidrs = cidrs,
            )
        }

    /** The public endpoint's addresses, from the access `init` recorded. */
    fun publicAccessCidrs(init: AwsEksInitConfig): List<String> =
        when (init.endpointAccess) {
            EksEndpointAccess.CALLER -> listOf(parts.settings.callerCidr())
            EksEndpointAccess.OPEN -> listOf(EksConstants.OPEN_CIDR)
        }

    /** `init --open` opens the endpoint, `init --no-open` narrows it, and neither leaves the default. */
    private fun endpointAccess(open: Boolean?): EksEndpointAccess =
        when (open) {
            true -> EksEndpointAccess.OPEN
            false -> EksEndpointAccess.CALLER
            null -> EksConstants.DEFAULT_ENDPOINT_ACCESS
        }

    /** The recorded names, or the names for this cluster saved before anything is made. */
    private fun recordNames(
        state: ClusterState,
        name: String,
    ): AwsEksInfrastructure =
        state.eksInfrastructure ?: run {
            val names = AwsEksInfrastructure.of(EksNames.of(name, state.clusterId))
            parts.stateManager
                .update { it.updateInfrastructure { names } }
                .eksInfrastructure ?: names
        }

    /** The user's tags, then the marker tags, the cluster id and the owner, which no user tag replaces. */
    private fun tagsFor(
        state: ClusterState,
        init: AwsEksInitConfig,
    ): Map<String, String> = init.tags + Constants.Vpc.MARKER_TAGS + (Constants.Vpc.CLUSTER_ID_TAG_KEY to state.clusterId) + ownerTag()

    private fun ownerTag(): Pair<String, String> = EksConstants.OWNER_TAG_KEY to parts.settings.ownerEmail()

    /**
     * Makes or resumes the cluster's VPC, with one public subnet per zone, DNS hostnames on, which
     * EKS nodes need, and no SSH rule; the VPC is recorded as soon as it is made.
     */
    private fun ensureNetwork(
        state: ClusterState,
        init: AwsEksInitConfig,
        names: AwsEksInfrastructure,
    ): EksNetworkIds {
        val vpc =
            parts.aws.vpc.ensure(
                ClusterVpcRequest(
                    clusterName = names.clusterName,
                    clusterId = state.clusterId,
                    recordedVpcId = names.vpcId,
                    cidr = names.cidr,
                    region = parts.settings.region,
                    zones = init.zones,
                    tags = init.tags + ownerTag(),
                    sshIngress = false,
                    dnsHostnames = true,
                ),
            ) { vpcId, cidr -> parts.record { it.copy(vpcId = vpcId, cidr = cidr) } }
        val network = EksNetworkIds(vpc.subnetIds, vpc.securityGroupId)
        parts.record { it.copy(network = network) }
        return network
    }
}
