package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.common.Constants
import java.time.Duration

/**
 * The fixed values of the EKS target: the name prefix its IAM policy grants, the AWS managed
 * policies its roles carry, the AMI types, and how long each wait runs.
 */
object EksConstants {
    /**
     * The prefix of every name the EKS target gives: its IAM roles, its clusters, node groups and
     * launch templates. `iam-policy-eks.json` grants `role/edl-eks-*`, and its network cleanup
     * statements match the `aws:eks:cluster-name` EKS puts on the resources it makes, so each EKS
     * cluster name must start with it.
     */
    const val ROLE_NAME_PREFIX = "edl-eks-"

    /** The longest EKS cluster, node group or launch template name the target gives. */
    const val MAX_NAME_LENGTH = 100

    /** How many characters of the cluster id the resource names carry. */
    const val ID_LENGTH = 8

    /** The fewest zones EKS accepts for a cluster's subnets. */
    const val MIN_ZONES = 2

    /** The zone letters a cluster uses when `init` names none, as on the VM target. */
    val DEFAULT_ZONES = listOf("a", "b", "c")

    /** The node group AMI type for x86 instance types. */
    const val AMI_TYPE_X86 = "AL2023_x86_64_STANDARD"

    /** The node group AMI type for arm instance types. */
    const val AMI_TYPE_ARM = "AL2023_ARM_64_STANDARD"

    /** The public endpoint CIDR of a cluster whose endpoint is [EksEndpointAccess.OPEN]. */
    const val OPEN_CIDR = Constants.Network.EVERY_ADDRESS_CIDR

    /**
     * Which addresses the public endpoint allows when `init` is given neither `--open` nor `--no-open`.
     * It is open because this machine's address as checkip sees it is not always the address the
     * endpoint sees: behind a VPN whose egress to EKS differs, a `/32` endpoint never answers.
     */
    val DEFAULT_ENDPOINT_ACCESS = EksEndpointAccess.OPEN

    /** The AWS managed policies of the cluster role. */
    val CLUSTER_ROLE_POLICIES = listOf("arn:aws:iam::aws:policy/AmazonEKSClusterPolicy")

    /** The AWS managed policies of the node role. */
    val NODE_ROLE_POLICIES =
        listOf(
            "arn:aws:iam::aws:policy/AmazonEKSWorkerNodePolicy",
            "arn:aws:iam::aws:policy/AmazonEKS_CNI_Policy",
            "arn:aws:iam::aws:policy/AmazonEC2ContainerRegistryReadOnly",
        )

    /** The access policy the caller's access entry is associated with, on the whole cluster. */
    const val CLUSTER_ADMIN_POLICY = "arn:aws:eks::aws:cluster-access-policy/AmazonEKSClusterAdminPolicy"

    /** The tag key naming the profile's owner on every resource. */
    const val OWNER_TAG_KEY = "Owner"

    /** How often each wait asks EKS again. */
    val POLL_INTERVAL: Duration = Duration.ofSeconds(POLL_INTERVAL_SECONDS)

    private const val POLL_INTERVAL_SECONDS = 15L

    /** The longest a cluster create or delete is waited for; a slow create takes 15 to 20 minutes. */
    val CLUSTER_TIMEOUT: Duration = Duration.ofMinutes(CLUSTER_TIMEOUT_MINUTES)

    private const val CLUSTER_TIMEOUT_MINUTES = 30L

    /** The longest a node group create or delete is waited for. */
    val NODE_GROUP_TIMEOUT: Duration = Duration.ofMinutes(NODE_GROUP_TIMEOUT_MINUTES)

    private const val NODE_GROUP_TIMEOUT_MINUTES = 20L

    /** The longest a public endpoint update is waited for. */
    val ENDPOINT_UPDATE_TIMEOUT: Duration = Duration.ofMinutes(ENDPOINT_UPDATE_TIMEOUT_MINUTES)

    private const val ENDPOINT_UPDATE_TIMEOUT_MINUTES = 15L

    /** How long the bootstrap token's presigned URL is valid. */
    val TOKEN_EXPIRY: Duration = Duration.ofSeconds(TOKEN_EXPIRY_SECONDS)

    private const val TOKEN_EXPIRY_SECONDS = 60L
}
