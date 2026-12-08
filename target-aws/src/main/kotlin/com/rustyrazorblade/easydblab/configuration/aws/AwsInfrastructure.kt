package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.OpenSearchClusterState
import com.rustyrazorblade.easydblab.configuration.SparkClusterState
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import com.rustyrazorblade.easydblab.configuration.Infrastructure as TargetInfrastructure

/**
 * What `up` created for one cluster on AWS, recorded in `state.json` under `target.infrastructure`.
 *
 * It holds every per-cluster AWS name, so the [AwsLocation][com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation]
 * stays the region alone. Code outside `:target-aws` reads it through the [ClusterState] accessors
 * below, which return only neutral types, so it never names this class.
 *
 * @property vpcId the cluster's VPC, the resource every other one sits in
 * @property vpcSupplied true when the VPC came from `init --vpc`: it belongs to the user, so `down`
 *   never deletes it and removes only the resources this cluster created in it
 * @property network the VPC's subnets, security group, gateway and route table, for cleanup
 * @property emrCluster the EMR cluster Spark jobs run on, when one was created
 * @property openSearchDomain the OpenSearch domain, when one was created
 */
@Serializable
@SerialName(AwsInfrastructure.TYPE)
data class AwsInfrastructure(
    val vpcId: String? = null,
    val vpcSupplied: Boolean = false,
    val network: InfrastructureState? = null,
    val emrCluster: SparkClusterState? = null,
    val openSearchDomain: OpenSearchClusterState? = null,
) : TargetInfrastructure {
    companion object {
        /** The `type` of AWS infrastructure in `state.json`. */
        const val TYPE = "aws"
    }
}

/**
 * This cluster's AWS infrastructure, or null before `up`; fails naming the infrastructure's class when
 * the cluster is not on AWS. Only `:target-aws` uses it; other modules use the neutral accessors.
 */
val ClusterState.awsInfrastructure: AwsInfrastructure?
    get() =
        when (val infrastructure = target?.infrastructure) {
            null -> null
            is AwsInfrastructure -> infrastructure
            else -> error("This command needs an AWS cluster, but the cluster's infrastructure is '${infrastructure::class.simpleName}'.")
        }

/**
 * This cluster's AWS infrastructure, or null before `up` or when the cluster is not on AWS. The
 * neutral getters below read it, so a kit or status read on another target sees no AWS resource
 * instead of failing.
 */
private val ClusterState.awsInfrastructureOrNull: AwsInfrastructure?
    get() = target?.infrastructure as? AwsInfrastructure

/**
 * Replaces this cluster's AWS infrastructure with [change] of the current one (an empty one before
 * `up`). A change that leaves nothing recorded stores no infrastructure, as before `up`.
 * @throws IllegalStateException when the state records no target, or its infrastructure is not AWS
 */
fun ClusterState.updateAws(change: (AwsInfrastructure) -> AwsInfrastructure) =
    updateInfrastructure { change(awsInfrastructure ?: AwsInfrastructure()).takeUnless { it == AwsInfrastructure() } }

/** The cluster's VPC id, or null before `up` creates one or `init --vpc` records one, or off AWS. */
var ClusterState.vpcId: String?
    get() = awsInfrastructureOrNull?.vpcId
    set(value) = updateAws { it.copy(vpcId = value) }

/** Whether the cluster's VPC is the user's, from `init --vpc`; see [AwsInfrastructure.vpcSupplied]. */
var ClusterState.vpcSupplied: Boolean
    get() = awsInfrastructureOrNull?.vpcSupplied == true
    set(value) = updateAws { it.copy(vpcSupplied = value) }

/** The cluster's network resource ids, or null before `up` records them, or off AWS. */
val ClusterState.network: InfrastructureState?
    get() = awsInfrastructureOrNull?.network

/** Records [network] and its VPC as the cluster's, or clears both for null. */
fun ClusterState.updateNetwork(network: InfrastructureState?) = updateAws { it.copy(vpcId = network?.vpcId, network = network) }

/** The cluster's EMR cluster, or null when it has none or is not on AWS. */
var ClusterState.emrCluster: SparkClusterState?
    get() = awsInfrastructureOrNull?.emrCluster
    set(value) = updateAws { it.copy(emrCluster = value) }

/** The cluster's OpenSearch domain, or null when it has none or is not on AWS. */
var ClusterState.openSearchDomain: OpenSearchClusterState?
    get() = awsInfrastructureOrNull?.openSearchDomain
    set(value) = updateAws { it.copy(openSearchDomain = value) }
