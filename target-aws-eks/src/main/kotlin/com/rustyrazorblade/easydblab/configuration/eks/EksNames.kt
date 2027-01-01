package com.rustyrazorblade.easydblab.configuration.eks

/**
 * The names of the AWS resources one EKS cluster has, all derived from the cluster name the user
 * gave and the cluster id, so two workspaces never share a resource and a re-run finds the same one.
 *
 * Every name starts with [EksConstants.ROLE_NAME_PREFIX]: the roles because the IAM policy grants
 * `role/edl-eks-*`, and the cluster because EKS tags the security group and network interfaces it
 * makes with the cluster name, and the policy's cleanup statements match that prefix.
 *
 * @property cluster `edl-eks-<name>-<id8>`
 * @property nodeGroup `edl-eks-<name>-<id8>-db`
 * @property launchTemplate the same as [nodeGroup]
 * @property clusterRole `edl-eks-<id8>-cluster`
 * @property nodeRole `edl-eks-<id8>-node`
 */
data class EksNames(
    val cluster: String,
    val nodeGroup: String,
    val launchTemplate: String,
    val clusterRole: String,
    val nodeRole: String,
) {
    companion object {
        private const val NODE_GROUP_SUFFIX = "-db"
        private val validName = Regex("[A-Za-z0-9][A-Za-z0-9_-]*")

        /** The names for the cluster [name] with the id [clusterId]; [name] must pass [problem]. */
        fun of(
            name: String,
            clusterId: String,
        ): EksNames {
            problem(name, clusterId)?.let { throw IllegalArgumentException(it) }
            val id8 = clusterId.take(EksConstants.ID_LENGTH)
            val cluster = "${EksConstants.ROLE_NAME_PREFIX}$name-$id8"
            val nodeGroup = cluster + NODE_GROUP_SUFFIX
            return EksNames(
                cluster = cluster,
                nodeGroup = nodeGroup,
                launchTemplate = nodeGroup,
                clusterRole = "${EksConstants.ROLE_NAME_PREFIX}$id8-cluster",
                nodeRole = "${EksConstants.ROLE_NAME_PREFIX}$id8-node",
            )
        }

        /**
         * Why [name] cannot name an EKS cluster, or null when it can: it must start with a letter
         * or digit, use only letters, digits, `_` and `-`, and give a node group name of at most
         * [EksConstants.MAX_NAME_LENGTH] characters. A long name is refused, never cut.
         */
        fun problem(
            name: String,
            clusterId: String,
        ): String? {
            val nodeGroup = "${EksConstants.ROLE_NAME_PREFIX}$name-${clusterId.take(EksConstants.ID_LENGTH)}$NODE_GROUP_SUFFIX"
            return when {
                !validName.matches(name) ->
                    "The cluster name '$name' cannot name an EKS cluster: it must start with a letter or digit " +
                        "and use only letters, digits, '_' and '-'."
                nodeGroup.length > EksConstants.MAX_NAME_LENGTH ->
                    "The cluster name '$name' is too long for EKS: the node group name '$nodeGroup' has " +
                        "${nodeGroup.length} characters, and EKS takes at most ${EksConstants.MAX_NAME_LENGTH}. " +
                        "Use a name of at most ${maxNameLength()} characters."
                else -> null
            }
        }

        /** The longest name [problem] accepts. */
        fun maxNameLength(): Int =
            EksConstants.MAX_NAME_LENGTH - EksConstants.ROLE_NAME_PREFIX.length - 1 - EksConstants.ID_LENGTH -
                NODE_GROUP_SUFFIX.length
    }
}
