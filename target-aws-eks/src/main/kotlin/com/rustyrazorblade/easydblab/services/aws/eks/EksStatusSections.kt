package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInfrastructure
import com.rustyrazorblade.easydblab.configuration.eks.eksInfrastructure
import com.rustyrazorblade.easydblab.providers.aws.eks.EksApi
import com.rustyrazorblade.easydblab.services.lifecycle.StatusSection
import com.rustyrazorblade.easydblab.services.lifecycle.StatusSections

/**
 * The EKS sections of `status`: the cluster and the node group as EKS reports them now, and the
 * recorded VPC. EKS reports a node group's desired size but not how many nodes are ready; the
 * node list `status` prints from the cluster's API shows that. The API is built only when a section needs it,
 * so a workspace with nothing recorded makes no AWS call.
 */
class EksStatusSections(
    private val api: () -> EksApi,
) : StatusSections {
    companion object {
        /** The one line `status` prints before `up` has recorded anything. */
        const val NOTHING_RECORDED = "Nothing recorded yet: run 'up' to create the EKS cluster."
        private const val NOT_FOUND = "not found"
    }

    override fun sections(state: ClusterState): List<StatusSection> {
        val infra = state.eksInfrastructure ?: return listOf(StatusSection("EKS", listOf(NOTHING_RECORDED)))
        return listOf(cluster(infra), nodegroup(infra), StatusSection("Network", listOf("VPC: ${infra.vpcId ?: "not made yet"}")))
    }

    private fun cluster(infra: AwsEksInfrastructure): StatusSection {
        val view = api().describeCluster(infra.clusterName)
        val lines =
            if (view == null) {
                listOf("Name: ${infra.clusterName}", "Status: $NOT_FOUND")
            } else {
                listOf(
                    "Name: ${view.name}",
                    "Status: ${view.status}",
                    "Version: ${view.version ?: "-"}",
                    "Support: ${view.supportType ?: "-"}",
                    "Endpoint: ${view.endpoint ?: "-"}",
                )
            }
        return StatusSection("EKS cluster", lines)
    }

    private fun nodegroup(infra: AwsEksInfrastructure): StatusSection {
        val view = api().describeNodegroup(infra.clusterName, infra.nodeGroupName)
        val lines =
            if (view == null) {
                listOf("Name: ${infra.nodeGroupName}", "Status: $NOT_FOUND")
            } else {
                listOf(
                    "Name: ${view.name}",
                    "Status: ${view.status}",
                    "Desired size: ${view.desiredSize ?: "-"}",
                    "Instance type: ${view.instanceTypes.joinToString(", ").ifEmpty { "-" }}",
                ) + view.issues.map { "Health issue: $it" }
            }
        return StatusSection("EKS node group", lines)
    }
}
