package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.OpenSearchClusterState
import com.rustyrazorblade.easydblab.configuration.SparkClusterState
import com.rustyrazorblade.easydblab.configuration.aws.AwsInfrastructure

/**
 * This state on the AWS target at [region], as `init` records it, holding what `up` records: the
 * VPC (from [network] when [vpcId] is not given), the network, and the EMR cluster and OpenSearch
 * domain. With none of them, the target records no infrastructure, as before `up`.
 */
fun ClusterState.onAws(
    region: String = TestProfiles.REGION,
    vpcId: String? = null,
    vpcSupplied: Boolean = false,
    network: InfrastructureState? = null,
    emrCluster: SparkClusterState? = null,
    openSearchDomain: OpenSearchClusterState? = null,
): ClusterState {
    val infrastructure = AwsInfrastructure(vpcId ?: network?.vpcId, vpcSupplied, network, emrCluster, openSearchDomain)
    target = TestProfiles.awsTarget(region, infrastructure = infrastructure.takeUnless { it == AwsInfrastructure() })
    return this
}
