package com.rustyrazorblade.easydblab.providers.aws.eks

import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import software.amazon.awssdk.services.eks.EksClient
import software.amazon.awssdk.services.eks.model.AccessScope
import software.amazon.awssdk.services.eks.model.AccessScopeType
import software.amazon.awssdk.services.eks.model.AssociateAccessPolicyRequest
import software.amazon.awssdk.services.eks.model.AuthenticationMode
import software.amazon.awssdk.services.eks.model.Cluster
import software.amazon.awssdk.services.eks.model.CreateAccessConfigRequest
import software.amazon.awssdk.services.eks.model.CreateAccessEntryRequest
import software.amazon.awssdk.services.eks.model.CreateClusterRequest
import software.amazon.awssdk.services.eks.model.CreateNodegroupRequest
import software.amazon.awssdk.services.eks.model.DeleteClusterRequest
import software.amazon.awssdk.services.eks.model.DeleteNodegroupRequest
import software.amazon.awssdk.services.eks.model.DescribeAccessEntryRequest
import software.amazon.awssdk.services.eks.model.DescribeClusterRequest
import software.amazon.awssdk.services.eks.model.DescribeNodegroupRequest
import software.amazon.awssdk.services.eks.model.DescribeUpdateRequest
import software.amazon.awssdk.services.eks.model.LaunchTemplateSpecification
import software.amazon.awssdk.services.eks.model.Nodegroup
import software.amazon.awssdk.services.eks.model.NodegroupScalingConfig
import software.amazon.awssdk.services.eks.model.ResourceNotFoundException
import software.amazon.awssdk.services.eks.model.SupportType
import software.amazon.awssdk.services.eks.model.UpdateClusterConfigRequest
import software.amazon.awssdk.services.eks.model.UpgradePolicyRequest
import software.amazon.awssdk.services.eks.model.VpcConfigRequest
import software.amazon.awssdk.services.sts.StsClient

/**
 * [EksApi] on the SDK's EKS and STS clients. It maps each answer to a project type, and a
 * `ResourceNotFoundException` to null on a describe and to success on a delete.
 */
class SdkEksApi(
    private val eks: EksClient,
    private val sts: StsClient,
) : EksApi {
    override fun describeCluster(name: String): EksClusterView? =
        orNullWhenMissing { eks.describeCluster(DescribeClusterRequest.builder().name(name).build()).cluster().toView() }

    override fun createCluster(spec: EksClusterSpec) {
        eks.createCluster(
            CreateClusterRequest
                .builder()
                .name(spec.name)
                .roleArn(spec.roleArn)
                .resourcesVpcConfig(
                    VpcConfigRequest
                        .builder()
                        .subnetIds(spec.subnetIds)
                        .securityGroupIds(spec.securityGroupIds)
                        .endpointPublicAccess(true)
                        .endpointPrivateAccess(true)
                        .publicAccessCidrs(spec.publicAccessCidrs)
                        .build(),
                ).accessConfig(
                    CreateAccessConfigRequest
                        .builder()
                        .authenticationMode(AuthenticationMode.API)
                        .bootstrapClusterCreatorAdminPermissions(true)
                        .build(),
                ).upgradePolicy(UpgradePolicyRequest.builder().supportType(SupportType.STANDARD).build())
                .tags(spec.tags)
                .build(),
        )
    }

    override fun deleteCluster(name: String) {
        orNullWhenMissing { eks.deleteCluster(DeleteClusterRequest.builder().name(name).build()) }
    }

    override fun updatePublicAccessCidrs(
        clusterName: String,
        publicAccessCidrs: List<String>,
    ): String =
        eks
            .updateClusterConfig(
                UpdateClusterConfigRequest
                    .builder()
                    .name(clusterName)
                    .resourcesVpcConfig(
                        VpcConfigRequest
                            .builder()
                            .endpointPublicAccess(true)
                            .endpointPrivateAccess(true)
                            .publicAccessCidrs(publicAccessCidrs)
                            .build(),
                    ).build(),
            ).update()
            .id()

    override fun describeUpdate(
        clusterName: String,
        updateId: String,
    ): EksUpdateView {
        val update =
            eks
                .describeUpdate(
                    DescribeUpdateRequest
                        .builder()
                        .name(clusterName)
                        .updateId(updateId)
                        .build(),
                ).update()
        return EksUpdateView(
            id = update.id(),
            status = update.statusAsString(),
            errors = update.errors().map { "${it.errorCodeAsString()}: ${it.errorMessage()}" },
        )
    }

    override fun describeNodegroup(
        clusterName: String,
        name: String,
    ): EksNodegroupView? =
        orNullWhenMissing {
            eks
                .describeNodegroup(
                    DescribeNodegroupRequest
                        .builder()
                        .clusterName(clusterName)
                        .nodegroupName(name)
                        .build(),
                ).nodegroup()
                .toView()
        }

    override fun createNodegroup(spec: EksNodegroupSpec) {
        eks.createNodegroup(
            CreateNodegroupRequest
                .builder()
                .clusterName(spec.clusterName)
                .nodegroupName(spec.name)
                .scalingConfig(
                    NodegroupScalingConfig
                        .builder()
                        .minSize(spec.nodes.count)
                        .maxSize(spec.nodes.count)
                        .desiredSize(spec.nodes.count)
                        .build(),
                ).instanceTypes(spec.nodes.instanceType)
                .amiType(spec.nodes.amiType)
                .subnets(spec.subnetIds)
                .nodeRole(spec.nodeRoleArn)
                .launchTemplate(LaunchTemplateSpecification.builder().name(spec.launchTemplateName).build())
                .tags(spec.tags)
                .build(),
        )
    }

    override fun deleteNodegroup(
        clusterName: String,
        name: String,
    ) {
        orNullWhenMissing {
            eks.deleteNodegroup(
                DeleteNodegroupRequest
                    .builder()
                    .clusterName(clusterName)
                    .nodegroupName(name)
                    .build(),
            )
        }
    }

    override fun hasAccessEntry(
        clusterName: String,
        principalArn: String,
    ): Boolean =
        orNullWhenMissing {
            eks.describeAccessEntry(
                DescribeAccessEntryRequest
                    .builder()
                    .clusterName(clusterName)
                    .principalArn(principalArn)
                    .build(),
            )
        } != null

    override fun createAccessEntry(
        clusterName: String,
        principalArn: String,
    ) {
        eks.createAccessEntry(
            CreateAccessEntryRequest
                .builder()
                .clusterName(clusterName)
                .principalArn(principalArn)
                .build(),
        )
    }

    override fun associateClusterAdmin(
        clusterName: String,
        principalArn: String,
    ) {
        eks.associateAccessPolicy(
            AssociateAccessPolicyRequest
                .builder()
                .clusterName(clusterName)
                .principalArn(principalArn)
                .policyArn(EksConstants.CLUSTER_ADMIN_POLICY)
                .accessScope(AccessScope.builder().type(AccessScopeType.CLUSTER).build())
                .build(),
        )
    }

    override fun callerArn(): String = sts.getCallerIdentity().arn()

    private fun <T> orNullWhenMissing(call: () -> T): T? =
        try {
            call()
        } catch (e: ResourceNotFoundException) {
            null
        }

    private fun Cluster.toView(): EksClusterView =
        EksClusterView(
            name = name(),
            status = statusAsString(),
            version = version(),
            supportType = upgradePolicy()?.supportTypeAsString(),
            endpoint = endpoint(),
            caData = certificateAuthority()?.data(),
            publicAccessCidrs = resourcesVpcConfig()?.publicAccessCidrs().orEmpty(),
            issues = health()?.issues().orEmpty().map { "${it.codeAsString()}: ${it.message()}" },
        )

    private fun Nodegroup.toView(): EksNodegroupView =
        EksNodegroupView(
            name = nodegroupName(),
            status = statusAsString(),
            desiredSize = scalingConfig()?.desiredSize(),
            instanceTypes = instanceTypes().orEmpty(),
            issues =
                health()?.issues().orEmpty().map { issue ->
                    val resources = issue.resourceIds().orEmpty()
                    "${issue.codeAsString()}: ${issue.message()}" + if (resources.isEmpty()) "" else " (${resources.joinToString(", ")})"
                },
        )
}
