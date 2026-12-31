package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInfrastructure
import com.rustyrazorblade.easydblab.configuration.eks.eksInfrastructure
import com.rustyrazorblade.easydblab.events.eks.Eks
import com.rustyrazorblade.easydblab.providers.aws.eks.EksStatus
import com.rustyrazorblade.easydblab.services.aws.guardedTeardownStep
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterTeardown
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownOutcome
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownRequest

/**
 * `down` for an EKS cluster: removes every resource `up` recorded, and every VPC tagged with the
 * cluster id, in the order AWS allows.
 *
 * First the cluster and the node group are let settle, because EKS refuses node group calls while
 * either is being made or updated. Then each resource is removed once the resources it depends on
 * are gone; a step that fails, and every step that depends on it, is reported in
 * [TeardownOutcome.remaining], and the steps that do not depend on it still run. A resource that
 * is not there counts as removed, so a second `down` finishes what the first left. The record is
 * not changed here: the caller clears it when nothing remains.
 *
 * A dry run calls only the describes and reports in [TeardownOutcome.removed] what it would remove;
 * a describe that fails is reported in [TeardownOutcome.remaining], with the policy to attach when AWS denied it.
 */
class EksClusterTeardown(
    partsOf: () -> EksLifecycleParts,
) : ClusterTeardown {
    /** Builds it on [parts] at once. */
    constructor(parts: EksLifecycleParts) : this({ parts })

    private val parts: EksLifecycleParts by lazy(partsOf)

    /** The teardown steps, each with the steps that must have succeeded before it runs. */
    private enum class Step(
        vararg val after: Step,
    ) {
        NODE_GROUP,
        CLUSTER(NODE_GROUP),
        LAUNCH_TEMPLATE(NODE_GROUP),
        NODE_ROLE(NODE_GROUP),
        CLUSTER_ROLE(CLUSTER),
        VPC(NODE_GROUP, CLUSTER),
    }

    /** One resource to remove: its step, how it reads in the outcome, and how to look for and remove it. */
    private class Resource(
        val step: Step,
        val label: String,
        val exists: () -> Boolean,
        val remove: () -> Unit,
    )

    private val api get() = parts.aws.api
    private val waits get() = parts.aws.waits

    override fun teardown(request: TeardownRequest): TeardownOutcome =
        parts.permissions.mapped {
            val state = parts.stateManager.load()
            val infra = state.eksInfrastructure
            // The cluster id is a UUID that each `init` makes, so the tag matches only this workspace's VPCs.
            val vpcs = (listOfNotNull(infra?.vpcId) + parts.aws.network.vpcsTaggedWith(state.clusterId)).distinct()
            val resources = infra?.let(::recorded).orEmpty() + vpcs.map(::vpc)
            if (request.dryRun) dryRun(resources) else remove(resources)
        }

    /** Looks for each resource; a look that fails is reported in [TeardownOutcome.remaining], as [remove] reports a failed step. */
    private fun dryRun(resources: List<Resource>): TeardownOutcome {
        val removed = mutableListOf<String>()
        val remaining = mutableListOf<String>()
        resources.forEach { resource ->
            guardedTeardownStep { resource.exists() }
                .onSuccess { exists -> if (exists) removed += resource.label }
                .onFailure { e ->
                    parts.permissions.reportDenied(e)
                    remaining += "${resource.label}: ${e.message}"
                }
        }
        return TeardownOutcome(removed, remaining)
    }

    private fun remove(resources: List<Resource>): TeardownOutcome {
        val failed = mutableSetOf<Step>()
        val removed = mutableListOf<String>()
        val remaining = mutableListOf<String>()
        resources.forEach { resource ->
            val blockedBy = resource.step.after.filter { it in failed }
            if (blockedBy.isNotEmpty()) {
                failed += resource.step
                remaining += "${resource.label} (not tried: it needs the ${blockedBy.joinToString(" and ") { it.label() }} removed first)"
                return@forEach
            }
            guardedTeardownStep { resource.remove() }
                .onSuccess { removed += resource.label }
                .onFailure { e ->
                    parts.permissions.reportDenied(e)
                    failed += resource.step
                    remaining += "${resource.label}: ${e.message}"
                }
        }
        return TeardownOutcome(removed, remaining)
    }

    private fun Step.label(): String = name.lowercase().replace('_', ' ')

    private fun recorded(infra: AwsEksInfrastructure): List<Resource> {
        val cluster = infra.clusterName
        val nodegroup = infra.nodeGroupName
        val roles = parts.aws.roles
        val templates = parts.aws.templates
        return listOf(
            Resource(Step.NODE_GROUP, "EKS node group $nodegroup", { api.describeNodegroup(cluster, nodegroup) != null }) {
                removeNodegroup(cluster, nodegroup)
            },
            Resource(Step.CLUSTER, "EKS cluster $cluster", { api.describeCluster(cluster) != null }) { removeCluster(cluster) },
            Resource(Step.LAUNCH_TEMPLATE, "launch template ${infra.launchTemplateName}", { templates.exists(infra.launchTemplateName) }) {
                templates.delete(infra.launchTemplateName)
            },
            Resource(Step.NODE_ROLE, "IAM role ${infra.nodeRoleName}", { roles.exists(infra.nodeRoleName) }) {
                roles.delete(infra.nodeRoleName)
            },
            Resource(Step.CLUSTER_ROLE, "IAM role ${infra.clusterRoleName}", { roles.exists(infra.clusterRoleName) }) {
                roles.delete(infra.clusterRoleName)
            },
        )
    }

    private fun vpc(vpcId: String): Resource =
        Resource(Step.VPC, "VPC $vpcId", { parts.aws.network.exists(vpcId) }) {
            val errors = parts.aws.network.teardown(vpcId)
            check(errors.isEmpty()) { errors.joinToString("; ") }
        }

    /** Lets the cluster and then the node group settle, then deletes the node group and waits until it is gone. */
    private fun removeNodegroup(
        cluster: String,
        nodegroup: String,
    ) {
        waits.clusterSettled(cluster) ?: return
        val view = waits.nodegroupSettled(cluster, nodegroup) ?: return
        parts.eventBus.emit(Eks.NodeGroupDeleting(nodegroup))
        if (view.status != EksStatus.DELETING) api.deleteNodegroup(cluster, nodegroup)
        waits.nodegroupGone(cluster, nodegroup)
        parts.eventBus.emit(Eks.NodeGroupDeleted(nodegroup))
    }

    /**
     * Deletes the cluster and waits until it is gone; EKS removes the security group it made with it.
     * It runs only after the node group step, which let the cluster settle, so one describe is enough.
     */
    private fun removeCluster(cluster: String) {
        val view = api.describeCluster(cluster) ?: return
        parts.eventBus.emit(Eks.ClusterDeleting(cluster))
        if (view.status != EksStatus.DELETING) api.deleteCluster(cluster)
        waits.clusterGone(cluster)
        parts.eventBus.emit(Eks.ClusterDeleted(cluster))
    }
}
