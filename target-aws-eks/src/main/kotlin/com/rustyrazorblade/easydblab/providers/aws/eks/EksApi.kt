package com.rustyrazorblade.easydblab.providers.aws.eks

/**
 * The EKS calls the EKS target makes, and the STS call that names the caller, in project types.
 *
 * It is the seam the lifecycle adapters are tested on: a recording fake stands in for EKS, whose
 * API LocalStack Community does not serve. A describe returns null for a resource that is not
 * there; a delete of a resource that is not there returns normally. Every other failure is the
 * SDK's own exception, so a caller can tell a resource in use or a role IAM has not yet spread
 * from any other refusal.
 */
interface EksApi {
    /** The cluster [name], or null when there is none. */
    fun describeCluster(name: String): EksClusterView?

    /** Asks EKS to make the cluster [spec] names. */
    fun createCluster(spec: EksClusterSpec)

    /** Asks EKS to delete the cluster [name]. */
    fun deleteCluster(name: String)

    /** Limits the public endpoint of [clusterName] to [publicAccessCidrs]; returns the update's id. */
    fun updatePublicAccessCidrs(
        clusterName: String,
        publicAccessCidrs: List<String>,
    ): String

    /** The update [updateId] of [clusterName]. */
    fun describeUpdate(
        clusterName: String,
        updateId: String,
    ): EksUpdateView

    /** The node group [name] of [clusterName], or null when there is none. */
    fun describeNodegroup(
        clusterName: String,
        name: String,
    ): EksNodegroupView?

    /** Asks EKS to make the node group [spec] names. */
    fun createNodegroup(spec: EksNodegroupSpec)

    /** Asks EKS to delete the node group [name] of [clusterName]. */
    fun deleteNodegroup(
        clusterName: String,
        name: String,
    )

    /** Whether [principalArn] has an access entry on [clusterName]. */
    fun hasAccessEntry(
        clusterName: String,
        principalArn: String,
    ): Boolean

    /** Gives [principalArn] an access entry on [clusterName], with no policy. */
    fun createAccessEntry(
        clusterName: String,
        principalArn: String,
    )

    /** Associates the cluster admin policy, on the whole cluster, with the access entry of [principalArn]; a second call changes nothing. */
    fun associateClusterAdmin(
        clusterName: String,
        principalArn: String,
    )

    /** The ARN STS reports for the caller: an IAM user, or an assumed role's session. */
    fun callerArn(): String
}

/** The EKS states the target acts on; EKS reports each as an upper-case string. */
object EksStatus {
    const val ACTIVE = "ACTIVE"
    const val CREATING = "CREATING"
    const val UPDATING = "UPDATING"
    const val DELETING = "DELETING"
    const val FAILED = "FAILED"
    const val CREATE_FAILED = "CREATE_FAILED"
    const val DELETE_FAILED = "DELETE_FAILED"
    const val DEGRADED = "DEGRADED"

    /** An update's states. */
    const val UPDATE_SUCCESSFUL = "Successful"
    const val UPDATE_FAILED = "Failed"
    const val UPDATE_CANCELLED = "Cancelled"
}

/**
 * What EKS reports about a cluster.
 *
 * @property caData the API server's CA certificate, base64 PEM
 * @property publicAccessCidrs the addresses the public endpoint accepts
 * @property issues the cluster's health issues, each as one line
 */
data class EksClusterView(
    val name: String,
    val status: String,
    val version: String? = null,
    val supportType: String? = null,
    val endpoint: String? = null,
    val caData: String? = null,
    val publicAccessCidrs: List<String> = emptyList(),
    val issues: List<String> = emptyList(),
)

/**
 * What EKS reports about a node group.
 *
 * @property issues the node group's health issues, each as one line
 */
data class EksNodegroupView(
    val name: String,
    val status: String,
    val desiredSize: Int? = null,
    val instanceTypes: List<String> = emptyList(),
    val issues: List<String> = emptyList(),
)

/** What EKS reports about a cluster update, with its errors as lines. */
data class EksUpdateView(
    val id: String,
    val status: String,
    val errors: List<String> = emptyList(),
)

/**
 * The cluster `up` asks EKS for: the EKS default version on standard support, with logging off,
 * the public and private endpoint, and the `API` access mode with the creator as admin.
 */
data class EksClusterSpec(
    val name: String,
    val roleArn: String,
    val subnetIds: List<String>,
    val securityGroupIds: List<String>,
    val publicAccessCidrs: List<String>,
    val tags: Map<String, String>,
)

/** The node group `up` asks EKS for, on the subnets, role and launch template it names. */
data class EksNodegroupSpec(
    val clusterName: String,
    val name: String,
    val nodes: EksNodes,
    val subnetIds: List<String>,
    val nodeRoleArn: String,
    val launchTemplateName: String,
    val tags: Map<String, String>,
)

/**
 * The nodes of a node group: min, max and desired size all [count].
 *
 * @property amiType the EKS AMI type for the instance type's architecture
 */
data class EksNodes(
    val count: Int,
    val instanceType: String,
    val amiType: String,
)
