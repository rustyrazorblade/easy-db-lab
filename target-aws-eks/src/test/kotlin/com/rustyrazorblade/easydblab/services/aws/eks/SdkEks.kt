package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterView
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodegroupSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodegroupView
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodes
import software.amazon.awssdk.core.SdkRequest
import software.amazon.awssdk.services.eks.EksClient
import software.amazon.awssdk.services.eks.model.AccessEntry
import software.amazon.awssdk.services.eks.model.AssociateAccessPolicyRequest
import software.amazon.awssdk.services.eks.model.AssociateAccessPolicyResponse
import software.amazon.awssdk.services.eks.model.Certificate
import software.amazon.awssdk.services.eks.model.Cluster
import software.amazon.awssdk.services.eks.model.ClusterHealth
import software.amazon.awssdk.services.eks.model.ClusterIssue
import software.amazon.awssdk.services.eks.model.CreateAccessEntryRequest
import software.amazon.awssdk.services.eks.model.CreateAccessEntryResponse
import software.amazon.awssdk.services.eks.model.CreateClusterRequest
import software.amazon.awssdk.services.eks.model.CreateClusterResponse
import software.amazon.awssdk.services.eks.model.CreateNodegroupRequest
import software.amazon.awssdk.services.eks.model.CreateNodegroupResponse
import software.amazon.awssdk.services.eks.model.DeleteClusterRequest
import software.amazon.awssdk.services.eks.model.DeleteClusterResponse
import software.amazon.awssdk.services.eks.model.DeleteNodegroupRequest
import software.amazon.awssdk.services.eks.model.DeleteNodegroupResponse
import software.amazon.awssdk.services.eks.model.DescribeAccessEntryRequest
import software.amazon.awssdk.services.eks.model.DescribeAccessEntryResponse
import software.amazon.awssdk.services.eks.model.DescribeClusterRequest
import software.amazon.awssdk.services.eks.model.DescribeClusterResponse
import software.amazon.awssdk.services.eks.model.DescribeNodegroupRequest
import software.amazon.awssdk.services.eks.model.DescribeNodegroupResponse
import software.amazon.awssdk.services.eks.model.DescribeUpdateRequest
import software.amazon.awssdk.services.eks.model.DescribeUpdateResponse
import software.amazon.awssdk.services.eks.model.ErrorDetail
import software.amazon.awssdk.services.eks.model.InvalidParameterException
import software.amazon.awssdk.services.eks.model.Issue
import software.amazon.awssdk.services.eks.model.Nodegroup
import software.amazon.awssdk.services.eks.model.NodegroupHealth
import software.amazon.awssdk.services.eks.model.NodegroupScalingConfig
import software.amazon.awssdk.services.eks.model.ResourceNotFoundException
import software.amazon.awssdk.services.eks.model.Update
import software.amazon.awssdk.services.eks.model.UpdateClusterConfigRequest
import software.amazon.awssdk.services.eks.model.UpdateClusterConfigResponse
import software.amazon.awssdk.services.eks.model.UpgradePolicyResponse
import software.amazon.awssdk.services.eks.model.VpcConfigResponse
import software.amazon.awssdk.services.sts.StsClient
import software.amazon.awssdk.services.sts.model.GetCallerIdentityRequest
import software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse

/**
 * The SDK's [EksClient] and [StsClient] over a [RecordingEksApi], so the real `SdkEksApi` runs
 * on a scripted EKS that a test arranges directly.
 *
 * Each call is recorded in [calls] as IAM authorizes it: the EKS action on the cluster or node
 * group ARN with the `aws:RequestTag` keys of a create, and for a create also `eks:TagResource`,
 * `iam:PassRole` of the role it names (with `iam:PassedToService`), and
 * `iam:CreateServiceLinkedRole` of the service role EKS makes on first use (with
 * `iam:AWSServiceName`). A describe of a missing resource, and a delete of one, throw the SDK's
 * `ResourceNotFoundException`, as EKS does. A create EKS refuses (a `logging` object that names
 * no `clusterLogging`) throws the SDK's `InvalidParameterException`, as EKS does.
 */
class SdkEks(
    private val fake: RecordingEksApi,
    private val calls: AwsCallLog,
    private val region: String = EksRig.REGION,
    private val account: String = InMemoryIam.ACCOUNT,
) {
    private companion object {
        const val EKS_SERVICE = "eks.amazonaws.com"
        const val NODEGROUP_SERVICE = "eks-nodegroup.amazonaws.com"
        const val ISSUE_SEPARATOR = ": "
        const val ACCESS_ENTRY_ID = "0a1b2c3d-0000-4000-8000-000000000000"
    }

    val eks: EksClient = sdkClient(EksClient::class.java, ::answer)
    val sts: StsClient = sdkClient(StsClient::class.java, ::answerSts)

    private fun clusterArn(name: String): String = "arn:aws:eks:$region:$account:cluster/$name"

    /** The ARN IAM authorizes an access entry's calls on: the cluster, the principal's type, account and name, an id. */
    private fun accessEntryArn(
        cluster: String,
        principalArn: String,
    ): String = "arn:aws:eks:$region:$account:access-entry/$cluster/role/$account/${principalArn.substringAfterLast('/')}/$ACCESS_ENTRY_ID"

    private fun nodegroupArn(
        cluster: String,
        nodegroup: String,
    ): String = "arn:aws:eks:$region:$account:nodegroup/$cluster/$nodegroup/*"

    private fun serviceRoleArn(service: String): String = "arn:aws:iam::$account:role/aws-service-role/$service/*"

    private fun record(
        action: String,
        resource: String,
        context: Map<String, List<String>> = emptyMap(),
    ) {
        calls.add(AwsCall(action, resource, context))
    }

    private fun notFound(what: String): ResourceNotFoundException = ResourceNotFoundException.builder().message("No $what found").build()

    private fun answer(request: SdkRequest): Any? = clusterCalls(request) ?: nodegroupCalls(request) ?: accessCalls(request)

    private fun answerSts(request: SdkRequest): Any? =
        when (request) {
            is GetCallerIdentityRequest -> {
                record("sts:GetCallerIdentity", "*")
                GetCallerIdentityResponse
                    .builder()
                    .arn(fake.callerArn())
                    .account(account)
                    .build()
            }
            else -> null
        }

    private fun clusterCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeClusterRequest -> {
                record("eks:DescribeCluster", clusterArn(request.name()))
                val view = fake.describeCluster(request.name()) ?: throw notFound("cluster ${request.name()}")
                DescribeClusterResponse.builder().cluster(cluster(view)).build()
            }
            is CreateClusterRequest -> {
                createCluster(request)
                CreateClusterResponse.builder().build()
            }
            is DeleteClusterRequest -> {
                record("eks:DeleteCluster", clusterArn(request.name()))
                val existed = fake.cluster.state != null
                fake.deleteCluster(request.name())
                if (!existed) throw notFound("cluster ${request.name()}")
                DeleteClusterResponse.builder().build()
            }
            is UpdateClusterConfigRequest -> {
                record("eks:UpdateClusterConfig", clusterArn(request.name()))
                val id = fake.updatePublicAccessCidrs(request.name(), request.resourcesVpcConfig().publicAccessCidrs())
                UpdateClusterConfigResponse.builder().update(Update.builder().id(id).build()).build()
            }
            is DescribeUpdateRequest -> {
                record("eks:DescribeUpdate", clusterArn(request.name()))
                val view = fake.describeUpdate(request.name(), request.updateId())
                val errors =
                    view.errors.map {
                        ErrorDetail
                            .builder()
                            .errorCode(it.substringBefore(ISSUE_SEPARATOR))
                            .errorMessage(it.substringAfter(ISSUE_SEPARATOR))
                            .build()
                    }
                val update =
                    Update
                        .builder()
                        .id(view.id)
                        .status(view.status)
                        .errors(errors)
                        .build()
                DescribeUpdateResponse.builder().update(update).build()
            }
            else -> null
        }

    private fun nodegroupCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeNodegroupRequest -> {
                record("eks:DescribeNodegroup", nodegroupArn(request.clusterName(), request.nodegroupName()))
                val view =
                    fake.describeNodegroup(request.clusterName(), request.nodegroupName())
                        ?: throw notFound("node group ${request.nodegroupName()}")
                DescribeNodegroupResponse.builder().nodegroup(nodegroup(view)).build()
            }
            is CreateNodegroupRequest -> {
                createNodegroup(request)
                CreateNodegroupResponse.builder().build()
            }
            is DeleteNodegroupRequest -> {
                record("eks:DeleteNodegroup", nodegroupArn(request.clusterName(), request.nodegroupName()))
                val existed = fake.nodegroup.state != null
                fake.deleteNodegroup(request.clusterName(), request.nodegroupName())
                if (!existed) throw notFound("node group ${request.nodegroupName()}")
                DeleteNodegroupResponse.builder().build()
            }
            else -> null
        }

    private fun accessCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeAccessEntryRequest -> {
                record("eks:DescribeAccessEntry", accessEntryArn(request.clusterName(), request.principalArn()))
                if (!fake.hasAccessEntry(request.clusterName(), request.principalArn())) throw notFound("access entry")
                DescribeAccessEntryResponse
                    .builder()
                    .accessEntry(AccessEntry.builder().principalArn(request.principalArn()).build())
                    .build()
            }
            is CreateAccessEntryRequest -> {
                record("eks:CreateAccessEntry", clusterArn(request.clusterName()))
                fake.createAccessEntry(request.clusterName(), request.principalArn())
                CreateAccessEntryResponse.builder().build()
            }
            is AssociateAccessPolicyRequest -> {
                record("eks:AssociateAccessPolicy", accessEntryArn(request.clusterName(), request.principalArn()))
                fake.associateClusterAdmin(request.clusterName(), request.principalArn())
                AssociateAccessPolicyResponse.builder().build()
            }
            else -> null
        }

    private fun createCluster(request: CreateClusterRequest) {
        if (request.logging()?.clusterLogging()?.isEmpty() == true) {
            throw InvalidParameterException.builder().message("The clusterLogging parameter is required.").build()
        }
        val arn = clusterArn(request.name())
        recordCreate("eks:CreateCluster", arn, request.tags(), request.roleArn(), EKS_SERVICE)
        val vpc = request.resourcesVpcConfig()
        fake.createCluster(
            EksClusterSpec(
                request.name(),
                request.roleArn(),
                vpc.subnetIds(),
                vpc.securityGroupIds(),
                vpc.publicAccessCidrs(),
                request.tags(),
            ),
        )
    }

    private fun createNodegroup(request: CreateNodegroupRequest) {
        val arn = nodegroupArn(request.clusterName(), request.nodegroupName())
        recordCreate("eks:CreateNodegroup", arn, request.tags(), request.nodeRole(), NODEGROUP_SERVICE)
        val scaling = request.scalingConfig()
        fake.createNodegroup(
            EksNodegroupSpec(
                clusterName = request.clusterName(),
                name = request.nodegroupName(),
                nodes = EksNodes(scaling.desiredSize(), request.instanceTypes().single(), request.amiTypeAsString()),
                subnetIds = request.subnets(),
                nodeRoleArn = request.nodeRole(),
                launchTemplateName = request.launchTemplate().name(),
                tags = request.tags(),
            ),
        )
    }

    /** A create, as IAM checks it: the action, tag-on-create, passing the role to EKS, and the service-linked role. */
    private fun recordCreate(
        action: String,
        arn: String,
        tags: Map<String, String>,
        roleArn: String,
        linkedService: String,
    ) {
        record(action, arn, requestTags(tags))
        if (tags.isNotEmpty()) record("eks:TagResource", arn, requestTags(tags))
        record("iam:PassRole", roleArn, mapOf("iam:PassedToService" to listOf(EKS_SERVICE)))
        record("iam:CreateServiceLinkedRole", serviceRoleArn(linkedService), mapOf("iam:AWSServiceName" to listOf(linkedService)))
    }

    private fun cluster(view: EksClusterView): Cluster =
        Cluster
            .builder()
            .name(view.name)
            .status(view.status)
            .version(view.version)
            .upgradePolicy(UpgradePolicyResponse.builder().supportType(view.supportType).build())
            .endpoint(view.endpoint)
            .certificateAuthority(Certificate.builder().data(view.caData).build())
            .resourcesVpcConfig(VpcConfigResponse.builder().publicAccessCidrs(view.publicAccessCidrs).build())
            .health(ClusterHealth.builder().issues(view.issues.map(::clusterIssue)).build())
            .build()

    private fun clusterIssue(issue: String): ClusterIssue =
        ClusterIssue
            .builder()
            .code(issue.substringBefore(ISSUE_SEPARATOR))
            .message(issue.substringAfter(ISSUE_SEPARATOR))
            .build()

    private fun nodegroup(view: EksNodegroupView): Nodegroup =
        Nodegroup
            .builder()
            .nodegroupName(view.name)
            .status(view.status)
            .scalingConfig(NodegroupScalingConfig.builder().desiredSize(view.desiredSize).build())
            .instanceTypes(view.instanceTypes)
            .health(NodegroupHealth.builder().issues(view.issues.map(::nodegroupIssue)).build())
            .build()

    private fun nodegroupIssue(issue: String): Issue =
        Issue
            .builder()
            .code(issue.substringBefore(ISSUE_SEPARATOR))
            .message(issue.substringAfter(ISSUE_SEPARATOR))
            .build()
}
