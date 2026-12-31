package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInfrastructure
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInitConfig
import com.rustyrazorblade.easydblab.events.eks.Eks
import com.rustyrazorblade.easydblab.providers.aws.eks.EksCallerPrincipal
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterView
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodegroupSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodes
import com.rustyrazorblade.easydblab.providers.aws.eks.EksStatus
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import software.amazon.awssdk.services.eks.model.InvalidParameterException
import software.amazon.awssdk.services.eks.model.UnsupportedAvailabilityZoneException

/**
 * The EKS steps of `up`, each of which looks its resource up first: the cluster, its public
 * endpoint, the caller's access entry, and the node group.
 */
internal class EksClusterSteps(
    private val parts: EksLifecycleParts,
) {
    private companion object {
        /** What EKS says while IAM has not yet spread a role made a moment ago. */
        const val NOT_YET_ASSUMABLE = "cannot be assumed"
    }

    private val api = parts.aws.api
    private val waits = parts.aws.waits

    private val propagationRetry: RetryConfig =
        RetryConfig
            .from<Any>(parts.settings.retryBase)
            .retryOnException(::isRolePropagation)
            .build()

    /** The cluster [name], made when missing and waited for while it is being made or updated. */
    fun ensureCluster(
        name: String,
        roleArn: String,
        placement: EksPlacement,
    ): EksClusterView {
        val existing = api.describeCluster(name)
        val active =
            when (existing?.status) {
                null -> {
                    create(name, roleArn, placement)
                    waits.clusterActive(name)
                }
                EksStatus.ACTIVE -> existing
                EksStatus.CREATING, EksStatus.UPDATING -> waits.clusterActive(name)
                EksStatus.FAILED ->
                    error(
                        "EKS cluster $name failed to start (${existing.issues.joinToString("; ").ifEmpty { "no health issues" }}). " +
                            "Run 'down' to remove it, then 'up' again.",
                    )
                else -> error("EKS cluster $name is ${existing.status}: run 'down' to remove it, then 'up' again.")
            }
        parts.eventBus.emit(Eks.ClusterActive(name, active.endpoint.orEmpty()))
        return active
    }

    /** Limits the public endpoint of [cluster] to [cidrs] when it accepts other addresses, and waits for the update. */
    fun ensureEndpoint(
        cluster: EksClusterView,
        cidrs: List<String>,
    ) {
        if (cluster.publicAccessCidrs.toSet() == cidrs.toSet()) return
        parts.eventBus.emit(Eks.EndpointUpdating(cluster.name, cidrs))
        val updateId = api.updatePublicAccessCidrs(cluster.name, cidrs)
        waits.updateSuccessful(cluster.name, updateId)
    }

    /** Gives the caller an admin access entry on [clusterName] when it has none. */
    fun ensureAccessEntry(clusterName: String) {
        val principal = EksCallerPrincipal.toPrincipalArn(api.callerArn(), parts.aws.roles::rolePath)
        if (!api.hasAccessEntry(clusterName, principal)) api.grantClusterAdmin(clusterName, principal)
    }

    /**
     * The node group, made when missing. One that failed to be made is deleted and made again; one
     * that is degraded or failed to delete fails `up` with its health issues.
     */
    fun ensureNodegroup(
        names: AwsEksInfrastructure,
        init: AwsEksInitConfig,
        nodeRoleArn: String,
        placement: EksPlacement,
    ) {
        val cluster = names.clusterName
        val nodegroup = names.nodeGroupName
        val existing = api.describeNodegroup(cluster, nodegroup)
        val spec =
            EksNodegroupSpec(
                clusterName = cluster,
                name = nodegroup,
                nodes = EksNodes(init.nodeCount, init.instanceType, init.amiType),
                subnetIds = placement.subnetIds,
                nodeRoleArn = nodeRoleArn,
                launchTemplateName = names.launchTemplateName,
                tags = placement.tags,
            )
        when (existing?.status) {
            null -> createNodegroup(spec)
            EksStatus.ACTIVE -> Unit
            EksStatus.CREATE_FAILED, EksStatus.DELETING -> {
                if (existing.status == EksStatus.CREATE_FAILED) api.deleteNodegroup(cluster, nodegroup)
                waits.nodegroupGone(cluster, nodegroup)
                createNodegroup(spec)
            }
            EksStatus.DELETE_FAILED, EksStatus.DEGRADED ->
                error(
                    "EKS node group $nodegroup is ${existing.status}: ${existing.issues.joinToString(
                        "; ",
                    ).ifEmpty { "no health issues" }}. " +
                        "Run 'down' to remove it, then 'up' again.",
                )
            else -> waits.nodegroupActive(cluster, nodegroup)
        }
        parts.eventBus.emit(Eks.NodeGroupActive(nodegroup))
    }

    private fun create(
        name: String,
        roleArn: String,
        placement: EksPlacement,
    ) {
        parts.eventBus.emit(Eks.ClusterCreating(name))
        val spec =
            EksClusterSpec(
                name,
                roleArn,
                placement.subnetIds,
                listOf(placement.securityGroupId),
                placement.publicAccessCidrs,
                placement.tags,
            )
        try {
            withPropagationRetry("create-cluster-$name") { api.createCluster(spec) }
        } catch (e: UnsupportedAvailabilityZoneException) {
            throw IllegalArgumentException(
                "EKS cannot use one of the zones of cluster $name: ${e.awsErrorDetails()?.errorMessage() ?: e.message}. " +
                    "The zones it can use are ${e.validZones().joinToString(", ")}: run 'down', then 'init --clean' with --azs " +
                    "set to letters of those zones.",
                e,
            )
        }
    }

    private fun createNodegroup(spec: EksNodegroupSpec) {
        parts.eventBus.emit(Eks.NodeGroupCreating(spec.name, spec.nodes.count))
        withPropagationRetry("create-nodegroup-${spec.name}") { api.createNodegroup(spec) }
        waits.nodegroupActive(spec.clusterName, spec.name)
    }

    private fun withPropagationRetry(
        name: String,
        call: () -> Unit,
    ) {
        Retry.decorateRunnable(Retry.of(name, propagationRetry), call).run()
    }

    private fun isRolePropagation(failure: Throwable): Boolean =
        failure is InvalidParameterException && failure.message.orEmpty().contains(NOT_YET_ASSUMABLE)
}
