package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.services.aws.VpcNetworks
import software.amazon.awssdk.services.ec2.model.Ec2Exception

/**
 * The VPCs of an EKS cluster as `down` finds and removes them, on the shared [VpcNetworks]. `up`
 * makes the VPC with the shared `ClusterVpc`.
 */
class EksNetwork(
    private val vpcService: VpcService,
    private val networks: VpcNetworks,
) {
    private companion object {
        const val VPC_NOT_FOUND = "InvalidVpcID.NotFound"
    }

    /** The VPCs tagged with [clusterId], the ones an `up` made even when it stopped before recording them. */
    fun vpcsTaggedWith(clusterId: String): List<String> = vpcService.findVpcsByTag(Constants.Vpc.CLUSTER_ID_TAG_KEY, clusterId)

    /** Whether the VPC [vpcId] exists. */
    fun exists(vpcId: String): Boolean =
        try {
            vpcService.getVpcCidr(vpcId) != null
        } catch (e: Ec2Exception) {
            if (e.awsErrorDetails()?.errorCode() != VPC_NOT_FOUND) throw e
            false
        }

    /**
     * Removes the VPC [vpcId] with everything in it, including the network interfaces EKS left
     * `available`; returns one line per step that failed, empty when all of it is gone.
     */
    fun teardown(vpcId: String): List<String> {
        if (!exists(vpcId)) return emptyList()
        val errors = mutableListOf<String>()
        networks.teardown(networks.discover(vpcId).copy(deleteAvailableEnis = true), errors)
        return errors
    }
}
