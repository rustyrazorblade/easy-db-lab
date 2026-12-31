package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.aws.VpcInfrastructure
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.services.aws.ClusterVpc
import com.rustyrazorblade.easydblab.services.aws.ClusterVpcRequest
import com.rustyrazorblade.easydblab.services.aws.VpcNetworks
import software.amazon.awssdk.services.ec2.model.Ec2Exception

/**
 * The VPC of an EKS cluster: made or resumed by `up`, and found and removed by `down`. A port, so
 * the lifecycle tests run on a fake; the EC2 adapter is [Ec2EksNetwork].
 */
interface EksNetwork {
    /**
     * Makes or resumes the VPC [request] names, with one public subnet per zone, an internet
     * gateway and a security group, and DNS hostnames on, which EKS nodes need.
     *
     * @param record saves the VPC id and its CIDR as soon as either is new
     */
    fun ensure(
        request: EksNetworkRequest,
        record: (vpcId: String, cidr: String) -> Unit,
    ): VpcInfrastructure

    /** The VPCs tagged with [clusterId], the ones an `up` made even when it stopped before recording them. */
    fun vpcsTaggedWith(clusterId: String): List<String>

    /** Whether the VPC [vpcId] exists. */
    fun exists(vpcId: String): Boolean

    /**
     * Removes the VPC [vpcId] with everything in it, including the network interfaces EKS left
     * `available`; returns one line per step that failed, empty when all of it is gone.
     */
    fun teardown(vpcId: String): List<String>
}

/**
 * The VPC an EKS `up` asks for.
 *
 * @property tags the user's tags and the `Owner` tag; the marker and cluster id tags are added for each resource
 * @property zones the zone letters, one subnet each
 */
data class EksNetworkRequest(
    val clusterName: String,
    val clusterId: String,
    val recordedVpcId: String?,
    val cidr: String?,
    val region: String,
    val zones: List<String>,
    val tags: Map<String, String>,
)

/** [EksNetwork] on the shared AWS VPC code: [ClusterVpc] to make it, [VpcNetworks] to remove it. */
class Ec2EksNetwork(
    private val vpcService: VpcService,
    private val clusterVpc: ClusterVpc,
    private val networks: VpcNetworks,
) : EksNetwork {
    private companion object {
        const val VPC_NOT_FOUND = "InvalidVpcID.NotFound"
    }

    override fun ensure(
        request: EksNetworkRequest,
        record: (vpcId: String, cidr: String) -> Unit,
    ): VpcInfrastructure =
        clusterVpc.ensure(
            ClusterVpcRequest(
                clusterName = request.clusterName,
                clusterId = request.clusterId,
                recordedVpcId = request.recordedVpcId,
                cidr = request.cidr,
                region = request.region,
                zones = request.zones,
                tags = request.tags,
                sshIngress = false,
                dnsHostnames = true,
            ),
            record,
        )

    override fun vpcsTaggedWith(clusterId: String): List<String> = vpcService.findVpcsByTag(Constants.Vpc.CLUSTER_ID_TAG_KEY, clusterId)

    override fun exists(vpcId: String): Boolean =
        try {
            vpcService.getVpcCidr(vpcId) != null
        } catch (e: Ec2Exception) {
            if (e.awsErrorDetails()?.errorCode() != VPC_NOT_FOUND) throw e
            false
        }

    override fun teardown(vpcId: String): List<String> {
        if (!exists(vpcId)) return emptyList()
        val errors = mutableListOf<String>()
        networks.teardown(networks.discover(vpcId).copy(deleteAvailableEnis = true), errors)
        return errors
    }
}
