package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import com.rustyrazorblade.easydblab.providers.aws.eks.EksStatus
import software.amazon.awssdk.services.ec2.model.Ec2Exception
import software.amazon.awssdk.services.eks.model.EksException
import software.amazon.awssdk.services.eks.model.InvalidParameterException

/** Which command a scenario runs. */
enum class EksCommand { UP, DOWN }

/**
 * One AWS state an EKS `up` or `down` starts from, named once so the lifecycle tests and the
 * policy coverage test run the same cases.
 */
class EksScenario(
    val name: String,
    val command: EksCommand,
    val arrange: (EksRig) -> Unit,
) {
    override fun toString(): String = name
}

/** Every resume and `down` case of the EKS target, each as one [EksScenario]. */
object EksScenarios {
    const val NEW_CALLER_CIDR = "198.51.100.9/32"

    /** A failure of an EKS delete that is not one EKS reports as "not found". */
    fun eksFailure(message: String): EksException = EksException.builder().message(message).build() as EksException

    /** IAM has not yet spread the role a create names. */
    fun notYetAssumable(): InvalidParameterException =
        InvalidParameterException.builder().message("Role arn:aws:iam::111122223333:role/x cannot be assumed by EKS").build()

    private fun up(
        name: String,
        arrange: (EksRig) -> Unit,
    ) = EksScenario(name, EksCommand.UP, arrange)

    private fun down(
        name: String,
        arrange: (EksRig) -> Unit,
    ) = EksScenario(name, EksCommand.DOWN, arrange)

    val FIRST_UP = up("a first up") {}
    val ALL_ACTIVE = up("everything is active") { it.upAlreadyRan() }
    val CLUSTER_CREATING =
        up("the cluster is creating") {
            it.eks.cluster.rescript(listOf(EksStatus.CREATING, EksStatus.CREATING, EksStatus.ACTIVE))
            // The create that started it gave the caller an access entry.
            it.eks.accessEntries += it.eks.callerArn
        }
    val CLUSTER_FAILED =
        up("the cluster failed") {
            it.eks.cluster.rescript(listOf(EksStatus.FAILED))
            it.eks.clusterIssues = listOf("ClusterUnreachable: the subnets have no route")
        }
    val NODE_GROUP_CREATE_FAILED =
        up("the node group failed to be made") {
            it.upAlreadyRan()
            it.eks.nodegroup.rescript(listOf(EksStatus.CREATE_FAILED))
        }
    val NODE_GROUP_MISSING =
        up("the node group is missing") {
            it.upAlreadyRan()
            it.eks.nodegroup.rescript(listOf(null))
        }
    val NODE_POLICY_DETACHED =
        up("a node role policy was detached") {
            it.upAlreadyRan()
            it.iam.roles
                .getValue(EksRig.NODE_ROLE)
                .attached
                .remove(EksConstants.NODE_ROLE_POLICIES.first())
        }
    val CALLER_IP_CHANGED =
        up("the caller's address changed on an endpoint narrowed to it") {
            it.narrowEndpoint()
            it.upAlreadyRan()
            it.callerCidr = NEW_CALLER_CIDR
        }
    val NO_ACCESS_ENTRY =
        up("the caller has no access entry") {
            it.upAlreadyRan()
            it.eks.accessEntries.clear()
        }
    val ACCESS_ENTRY_WITHOUT_POLICY =
        up("an earlier up made the access entry and failed before its policy") {
            it.upAlreadyRan()
            it.eks.clusterAdmins.clear()
        }
    val ROLE_PROPAGATION =
        up("IAM has not yet spread the new roles") {
            it.eks.failNext("CreateCluster", notYetAssumable())
            it.eks.failNext("CreateNodegroup", notYetAssumable())
        }

    val DOWN_AFTER_UP = down("down after an up") { it.upAlreadyRan() }
    val DOWN_NODE_GROUP_CREATING =
        down("down while the node group is creating") {
            it.upAlreadyRan()
            it.eks.nodegroup.rescript(listOf(EksStatus.CREATING, EksStatus.ACTIVE))
        }
    val DOWN_CLUSTER_UPDATING =
        down("down while the cluster is updating") {
            it.upAlreadyRan()
            it.eks.cluster.rescript(listOf(EksStatus.UPDATING, EksStatus.ACTIVE))
        }
    val DOWN_EKS_GONE =
        down("down after the cluster and node group are gone") {
            it.upAlreadyRan()
            it.eks.nodegroup.rescript(listOf(null))
            it.eks.cluster.rescript(listOf(null))
        }
    val DOWN_NODE_GROUP_DELETE_FAILS =
        down("down when the node group delete fails") {
            it.upAlreadyRan()
            it.eks.failNext("DeleteNodegroup", eksFailure("node group delete refused"))
        }
    val DOWN_TEMPLATE_DELETE_FAILS =
        down("down when the launch template delete fails") {
            it.upAlreadyRan()
            it.failLaunchTemplateDelete(Ec2Exception.builder().message("launch template delete refused").build() as Ec2Exception)
        }
    val DOWN_CLUSTER_DELETE_FAILS =
        down("down when the cluster delete fails") {
            it.upAlreadyRan()
            it.eks.failNext("DeleteCluster", eksFailure("cluster delete refused"))
        }

    val ALL: List<EksScenario> =
        listOf(
            FIRST_UP,
            ALL_ACTIVE,
            CLUSTER_CREATING,
            CLUSTER_FAILED,
            NODE_GROUP_CREATE_FAILED,
            NODE_GROUP_MISSING,
            NODE_POLICY_DETACHED,
            CALLER_IP_CHANGED,
            NO_ACCESS_ENTRY,
            ACCESS_ENTRY_WITHOUT_POLICY,
            ROLE_PROPAGATION,
            DOWN_AFTER_UP,
            DOWN_NODE_GROUP_CREATING,
            DOWN_CLUSTER_UPDATING,
            DOWN_EKS_GONE,
            DOWN_NODE_GROUP_DELETE_FAILS,
            DOWN_TEMPLATE_DELETE_FAILS,
            DOWN_CLUSTER_DELETE_FAILS,
        )
}
