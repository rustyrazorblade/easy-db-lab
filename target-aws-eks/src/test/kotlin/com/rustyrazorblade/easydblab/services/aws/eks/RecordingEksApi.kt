package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.providers.aws.eks.EksApi
import com.rustyrazorblade.easydblab.providers.aws.eks.EksCallerPrincipal
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterView
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodegroupSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodegroupView
import com.rustyrazorblade.easydblab.providers.aws.eks.EksStatus
import com.rustyrazorblade.easydblab.providers.aws.eks.EksUpdateView
import software.amazon.awssdk.services.eks.model.ResourceInUseException
import software.amazon.awssdk.services.eks.model.ResourceNotFoundException

/**
 * One resource's status as a script of what successive describes see; null is "not there".
 *
 * The status between two describes is the one the last describe saw, so a call made right after a
 * describe is checked against what the caller saw.
 */
class ScriptedStatus(
    script: List<String?>,
) {
    private val pending = ArrayDeque<String?>()
    private var looked = false

    /** What the last describe saw, or the first status when nothing has looked yet. */
    var state: String? = null
        private set

    init {
        rescript(script)
    }

    /** Replaces the script; the next describe sees its first entry. */
    fun rescript(script: List<String?>) {
        require(script.isNotEmpty()) { "a status script needs at least one entry" }
        pending.clear()
        state = script.first()
        pending.addAll(script.drop(1))
        looked = false
    }

    /** One describe: the next status of the script, the last one again once it runs out. */
    fun look(): String? {
        if (looked && pending.isNotEmpty()) state = pending.removeFirst()
        looked = true
        return state
    }
}

/**
 * An in-memory EKS that refuses what EKS refuses.
 *
 * Each call is appended to [log] by its EKS action name. A create of a resource that is there, a
 * node group call while the cluster or the node group is being made or updated, a cluster delete
 * while a node group is there, and a node group create on a cluster that is not active each throw
 * `ResourceInUseException`, so a step that skips a wait fails as it would on AWS. [failNext]
 * queues a failure for the next call of an action.
 */
class RecordingEksApi(
    val log: MutableList<String> = mutableListOf(),
) : EksApi {
    companion object {
        const val ENDPOINT = "https://ABCDEF.gr7.us-west-2.eks.amazonaws.com"
        const val CA_DATA = "Q0EgZGF0YQ=="
        const val VERSION = "1.33"
        private const val UPDATE_ID = "update-1"
        private val CHANGING = setOf(EksStatus.CREATING, EksStatus.UPDATING)

        /** A script of [looks] describes that see `DELETING`, then not found. */
        fun deleting(looks: Int): List<String?> = List(looks) { EksStatus.DELETING } + listOf(null)
    }

    val cluster = ScriptedStatus(listOf(null))
    val nodegroup = ScriptedStatus(listOf(null))
    val update = ScriptedStatus(listOf(null))
    var clusterIssues: List<String> = emptyList()
    var nodegroupIssues: List<String> = emptyList()
    var updateErrors: List<String> = emptyList()
    var publicAccessCidrs: List<String> = emptyList()
    var callerArn: String = "arn:aws:iam::111122223333:user/tester"
    val accessEntries = mutableSetOf<String>()

    /** The principals whose access entry has the cluster admin policy. */
    val clusterAdmins = mutableSetOf<String>()

    /**
     * Whether a cluster create gives the caller an access entry, as EKS does for the creator. The
     * fake takes an assumed role's path to be `/`.
     */
    var bootstrapsCreator: Boolean = true

    /** What a describe sees after each create, and how many describes see `DELETING` after a delete. */
    private val afterCreateCluster: List<String?> = listOf(EksStatus.CREATING, EksStatus.ACTIVE)
    private val afterCreateNodegroup: List<String?> = listOf(EksStatus.CREATING, EksStatus.ACTIVE)
    private val afterUpdate: List<String?> = listOf("InProgress", EksStatus.UPDATE_SUCCESSFUL)
    var deletingLooks: Int = 2

    var clusterSpec: EksClusterSpec? = null
        private set
    var nodegroupSpec: EksNodegroupSpec? = null
        private set

    /** Runs after a cluster create succeeds, so a test can add what EKS makes with it. */
    var onClusterCreated: (EksClusterSpec) -> Unit = {}

    /** Runs at each describe, before it answers or fails, so a test clock can move one poll interval per look. */
    var onDescribe: () -> Unit = {}

    private val failures = mutableMapOf<String, ArrayDeque<RuntimeException>>()

    /** The next call of [action] throws [failure]. */
    fun failNext(
        action: String,
        failure: RuntimeException,
    ) {
        failures.getOrPut(action) { ArrayDeque() }.addLast(failure)
    }

    /** The calls of [action] in [log]. */
    fun count(action: String): Int = log.count { it == action }

    override fun describeCluster(name: String): EksClusterView? {
        call("DescribeCluster")
        val status = cluster.look() ?: return null
        return EksClusterView(
            name = name,
            status = status,
            version = VERSION,
            supportType = "STANDARD",
            endpoint = ENDPOINT,
            caData = CA_DATA,
            publicAccessCidrs = publicAccessCidrs,
            issues = clusterIssues,
        )
    }

    override fun createCluster(spec: EksClusterSpec) {
        call("CreateCluster")
        if (cluster.state != null) throw inUse("Cluster already exists with name: ${spec.name}")
        clusterSpec = spec
        publicAccessCidrs = spec.publicAccessCidrs
        cluster.rescript(afterCreateCluster)
        if (bootstrapsCreator) {
            val creator = EksCallerPrincipal.toPrincipalArn(callerArn) { "/" }
            accessEntries += creator
            clusterAdmins += creator
        }
        onClusterCreated(spec)
    }

    override fun deleteCluster(name: String) {
        call("DeleteCluster")
        val status = cluster.state ?: return
        if (nodegroup.state != null) throw inUse("Cluster has nodegroups attached")
        if (status in CHANGING) throw inUse("Cannot delete because cluster $name currently has an update in progress")
        cluster.rescript(deleting(deletingLooks))
    }

    override fun updatePublicAccessCidrs(
        clusterName: String,
        publicAccessCidrs: List<String>,
    ): String {
        call("UpdateClusterConfig")
        if (cluster.state != EksStatus.ACTIVE) throw inUse("Cluster $clusterName is ${cluster.state}")
        this.publicAccessCidrs = publicAccessCidrs
        update.rescript(afterUpdate)
        return UPDATE_ID
    }

    override fun describeUpdate(
        clusterName: String,
        updateId: String,
    ): EksUpdateView {
        call("DescribeUpdate")
        val status = update.look() ?: error("no update $updateId")
        return EksUpdateView(updateId, status, updateErrors)
    }

    override fun describeNodegroup(
        clusterName: String,
        name: String,
    ): EksNodegroupView? {
        call("DescribeNodegroup")
        val status = nodegroup.look() ?: return null
        return EksNodegroupView(
            name,
            status,
            nodegroupSpec?.nodes?.count,
            listOfNotNull(nodegroupSpec?.nodes?.instanceType),
            nodegroupIssues,
        )
    }

    override fun createNodegroup(spec: EksNodegroupSpec) {
        call("CreateNodegroup")
        if (cluster.state != EksStatus.ACTIVE) throw inUse("Cluster ${spec.clusterName} is ${cluster.state}")
        if (nodegroup.state != null) throw inUse("NodeGroup already exists with name ${spec.name}")
        nodegroupSpec = spec
        nodegroup.rescript(afterCreateNodegroup)
    }

    override fun deleteNodegroup(
        clusterName: String,
        name: String,
    ) {
        call("DeleteNodegroup")
        val status = nodegroup.state ?: return
        if (cluster.state in CHANGING) throw inUse("Cluster $clusterName is ${cluster.state}")
        if (status in CHANGING) throw inUse("Nodegroup $name is $status")
        nodegroup.rescript(deleting(deletingLooks))
    }

    override fun hasAccessEntry(
        clusterName: String,
        principalArn: String,
    ): Boolean {
        call("DescribeAccessEntry")
        return principalArn in accessEntries
    }

    override fun createAccessEntry(
        clusterName: String,
        principalArn: String,
    ) {
        call("CreateAccessEntry")
        if (principalArn in accessEntries) throw inUse("The specified access entry resource is already in use on this cluster.")
        accessEntries += principalArn
    }

    override fun associateClusterAdmin(
        clusterName: String,
        principalArn: String,
    ) {
        call("AssociateAccessPolicy")
        if (principalArn !in accessEntries) throw notFound("The specified principalArn could not be found.")
        clusterAdmins += principalArn
    }

    override fun callerArn(): String {
        call("GetCallerIdentity")
        return callerArn
    }

    private fun call(action: String) {
        log += action
        if (action.startsWith("Describe")) onDescribe()
        failures[action]?.removeFirstOrNull()?.let { throw it }
    }

    private fun inUse(message: String): ResourceInUseException = ResourceInUseException.builder().message(message).build()

    private fun notFound(message: String): ResourceNotFoundException = ResourceNotFoundException.builder().message(message).build()
}
