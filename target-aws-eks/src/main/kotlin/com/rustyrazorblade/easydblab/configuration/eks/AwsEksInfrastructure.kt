package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.Infrastructure
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What `up` made for one EKS cluster, recorded in `state.json` under `target.infrastructure`.
 *
 * Every name is recorded before the first create call, so a `down` after any failure finds each
 * resource an `up` may have made. The VPC id and CIDR are recorded the moment the VPC is made.
 *
 * @property clusterName the EKS cluster
 * @property nodeGroupName the database node group
 * @property launchTemplateName the node group's launch template, which carries the tags to the instances
 * @property clusterRoleName the IAM role the EKS control plane assumes
 * @property nodeRoleName the IAM role the nodes assume
 * @property vpcId the cluster's VPC, once made
 * @property cidr the VPC's block, once made
 * @property network the VPC's subnets and security group, once made
 * @property kubernetesVersion the version EKS gave the cluster, once it is active
 */
@Serializable
@SerialName(AwsEksInfrastructure.TYPE)
data class AwsEksInfrastructure(
    val clusterName: String,
    val nodeGroupName: String,
    val launchTemplateName: String,
    val clusterRoleName: String,
    val nodeRoleName: String,
    val vpcId: String? = null,
    val cidr: String? = null,
    val network: EksNetworkIds? = null,
    val kubernetesVersion: String? = null,
) : Infrastructure {
    companion object {
        /** The `type` of EKS infrastructure in `state.json`. */
        const val TYPE = "aws-eks"

        /** The infrastructure that records [names] and nothing made yet. */
        fun of(names: EksNames): AwsEksInfrastructure =
            AwsEksInfrastructure(
                clusterName = names.cluster,
                nodeGroupName = names.nodeGroup,
                launchTemplateName = names.launchTemplate,
                clusterRoleName = names.clusterRole,
                nodeRoleName = names.nodeRole,
            )
    }
}

/**
 * The network inside an EKS cluster's VPC that `up` made.
 *
 * @property subnetIds one subnet per zone, which the cluster and the node group use
 * @property securityGroupId the cluster security group `up` made (EKS makes its own beside it)
 */
@Serializable
data class EksNetworkIds(
    val subnetIds: List<String>,
    val securityGroupId: String,
)

/** The EKS infrastructure this state records, or null before `up`, after `down`, or on another target. */
val ClusterState.eksInfrastructure: AwsEksInfrastructure?
    get() = target?.infrastructure as? AwsEksInfrastructure
