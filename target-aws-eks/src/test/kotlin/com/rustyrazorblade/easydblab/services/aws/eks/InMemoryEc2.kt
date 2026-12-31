package com.rustyrazorblade.easydblab.services.aws.eks

import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.core.SdkRequest
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.AttachInternetGatewayRequest
import software.amazon.awssdk.services.ec2.model.AuthorizeSecurityGroupIngressRequest
import software.amazon.awssdk.services.ec2.model.AuthorizeSecurityGroupIngressResponse
import software.amazon.awssdk.services.ec2.model.CreateInternetGatewayRequest
import software.amazon.awssdk.services.ec2.model.CreateInternetGatewayResponse
import software.amazon.awssdk.services.ec2.model.CreateLaunchTemplateRequest
import software.amazon.awssdk.services.ec2.model.CreateLaunchTemplateResponse
import software.amazon.awssdk.services.ec2.model.CreateRouteRequest
import software.amazon.awssdk.services.ec2.model.CreateRouteResponse
import software.amazon.awssdk.services.ec2.model.CreateSecurityGroupRequest
import software.amazon.awssdk.services.ec2.model.CreateSecurityGroupResponse
import software.amazon.awssdk.services.ec2.model.CreateSubnetRequest
import software.amazon.awssdk.services.ec2.model.CreateSubnetResponse
import software.amazon.awssdk.services.ec2.model.CreateTagsRequest
import software.amazon.awssdk.services.ec2.model.CreateVpcRequest
import software.amazon.awssdk.services.ec2.model.CreateVpcResponse
import software.amazon.awssdk.services.ec2.model.DeleteInternetGatewayRequest
import software.amazon.awssdk.services.ec2.model.DeleteLaunchTemplateRequest
import software.amazon.awssdk.services.ec2.model.DeleteNetworkInterfaceRequest
import software.amazon.awssdk.services.ec2.model.DeleteRouteTableRequest
import software.amazon.awssdk.services.ec2.model.DeleteSecurityGroupRequest
import software.amazon.awssdk.services.ec2.model.DeleteSubnetRequest
import software.amazon.awssdk.services.ec2.model.DeleteVpcRequest
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse
import software.amazon.awssdk.services.ec2.model.DescribeInternetGatewaysRequest
import software.amazon.awssdk.services.ec2.model.DescribeInternetGatewaysResponse
import software.amazon.awssdk.services.ec2.model.DescribeLaunchTemplatesRequest
import software.amazon.awssdk.services.ec2.model.DescribeLaunchTemplatesResponse
import software.amazon.awssdk.services.ec2.model.DescribeNatGatewaysRequest
import software.amazon.awssdk.services.ec2.model.DescribeNatGatewaysResponse
import software.amazon.awssdk.services.ec2.model.DescribeNetworkInterfacesRequest
import software.amazon.awssdk.services.ec2.model.DescribeNetworkInterfacesResponse
import software.amazon.awssdk.services.ec2.model.DescribeRouteTablesRequest
import software.amazon.awssdk.services.ec2.model.DescribeRouteTablesResponse
import software.amazon.awssdk.services.ec2.model.DescribeSecurityGroupsRequest
import software.amazon.awssdk.services.ec2.model.DescribeSecurityGroupsResponse
import software.amazon.awssdk.services.ec2.model.DescribeSubnetsRequest
import software.amazon.awssdk.services.ec2.model.DescribeSubnetsResponse
import software.amazon.awssdk.services.ec2.model.DescribeVpcsRequest
import software.amazon.awssdk.services.ec2.model.DescribeVpcsResponse
import software.amazon.awssdk.services.ec2.model.DetachInternetGatewayRequest
import software.amazon.awssdk.services.ec2.model.DisassociateRouteTableRequest
import software.amazon.awssdk.services.ec2.model.Ec2Exception
import software.amazon.awssdk.services.ec2.model.Filter
import software.amazon.awssdk.services.ec2.model.InternetGateway
import software.amazon.awssdk.services.ec2.model.InternetGatewayAttachment
import software.amazon.awssdk.services.ec2.model.IpPermission
import software.amazon.awssdk.services.ec2.model.IpRange
import software.amazon.awssdk.services.ec2.model.LaunchTemplate
import software.amazon.awssdk.services.ec2.model.ModifySubnetAttributeRequest
import software.amazon.awssdk.services.ec2.model.ModifyVpcAttributeRequest
import software.amazon.awssdk.services.ec2.model.NetworkInterface
import software.amazon.awssdk.services.ec2.model.RevokeSecurityGroupEgressRequest
import software.amazon.awssdk.services.ec2.model.RevokeSecurityGroupEgressResponse
import software.amazon.awssdk.services.ec2.model.RevokeSecurityGroupIngressRequest
import software.amazon.awssdk.services.ec2.model.RevokeSecurityGroupIngressResponse
import software.amazon.awssdk.services.ec2.model.Route
import software.amazon.awssdk.services.ec2.model.RouteTable
import software.amazon.awssdk.services.ec2.model.RouteTableAssociation
import software.amazon.awssdk.services.ec2.model.SecurityGroup
import software.amazon.awssdk.services.ec2.model.Subnet
import software.amazon.awssdk.services.ec2.model.Tag
import software.amazon.awssdk.services.ec2.model.TagSpecification
import software.amazon.awssdk.services.ec2.model.Vpc
import software.amazon.awssdk.utils.builder.SdkBuilder

/**
 * An in-memory EC2 holding the VPC resources and launch templates the EKS target makes, behind a
 * real [Ec2Client] interface.
 *
 * Each call is recorded in [calls] as IAM authorizes it: a describe on `*`, a create on the type's
 * `*` with the `aws:RequestTag` keys of its tag specifications (and a second `ec2:CreateTags` with
 * `ec2:CreateAction`, as AWS checks tag-on-create), and any other call on the resource's ARN with
 * its `aws:ResourceTag` keys. A filter it does not know fails the call, so a describe never
 * matches by accident. Calls are also appended to [log] by action name.
 */
class InMemoryEc2(
    private val region: String = "us-west-2",
    private val account: String = InMemoryIam.ACCOUNT,
    private val calls: AwsCallLog = AwsCallLog(),
    val log: MutableList<String> = mutableListOf(),
) {
    /** One EC2 resource: its type as in an ARN, its id, its VPC, its tags and its other attributes. */
    class Resource(
        val type: String,
        val id: String,
        val vpcId: String?,
        val tags: MutableMap<String, String> = mutableMapOf(),
        val attrs: MutableMap<String, String> = mutableMapOf(),
        val ingress: MutableList<IpPermission> = mutableListOf(),
        val egress: MutableList<IpPermission> = mutableListOf(),
    )

    val resources = mutableMapOf<String, Resource>()
    private val issued = mutableMapOf<String, Int>()

    private val failures = mutableMapOf<String, ArrayDeque<RuntimeException>>()

    val client: Ec2Client = sdkClient(Ec2Client::class.java, ::answer)

    /** The next call of [action] throws [failure]. */
    fun failNext(
        action: String,
        failure: RuntimeException,
    ) {
        failures.getOrPut(action) { ArrayDeque() }.addLast(failure)
    }

    /** The resources of [type]. */
    fun ofType(type: String): List<Resource> = resources.values.filter { it.type == type }

    /** Adds a resource the way EKS adds one: with only the tags it gives, outside the target's calls. */
    fun seed(
        type: String,
        vpcId: String?,
        tags: Map<String, String>,
        attrs: Map<String, String> = emptyMap(),
        id: String = newId(type),
    ): Resource {
        val resource = Resource(type, id, vpcId, tags.toMutableMap(), attrs.toMutableMap())
        resources[resource.id] = resource
        return resource
    }

    /** The next id of [type], numbered per type, so the first VPC is `vpc-1` whatever was made before it. */
    private fun newId(type: String): String {
        val number = issued.getOrDefault(type, 0) + 1
        issued[type] = number
        return "${PREFIX.getValue(type)}-$number"
    }

    private fun arn(resource: Resource): String = "arn:aws:ec2:$region:$account:${resource.type}/${resource.id}"

    private fun begin(action: String) {
        log += action
        failures[action]?.removeFirstOrNull()?.let { throw it }
    }

    private fun describe(action: String) {
        begin(action)
        calls.add(AwsCall("ec2:$action", "*"))
    }

    private fun on(
        action: String,
        id: String,
    ): Resource {
        begin(action)
        val resource = resources[id] ?: throw ec2Error("${codeFor(id)}.NotFound", "The resource '$id' does not exist")
        calls.add(AwsCall("ec2:$action", arn(resource), resourceTags(resource.tags)))
        return resource
    }

    private fun create(
        action: String,
        type: String,
        vpcId: String?,
        specs: List<TagSpecification>,
    ): Resource {
        begin(action)
        val tags = specs.flatMap { it.tags() }.associate { it.key() to it.value() }
        vpcId?.let { id ->
            val vpc = resources[id] ?: throw ec2Error("InvalidVpcID.NotFound", "The vpc ID '$id' does not exist")
            calls.add(AwsCall("ec2:$action", arn(vpc), resourceTags(vpc.tags)))
        }
        val pattern = "arn:aws:ec2:$region:$account:$type/*"
        calls.add(AwsCall("ec2:$action", pattern, requestTags(tags)))
        if (tags.isNotEmpty()) calls.add(AwsCall("ec2:CreateTags", pattern, requestTags(tags) + ("ec2:CreateAction" to listOf(action))))
        return seed(type, vpcId, tags)
    }

    private fun codeFor(id: String): String =
        when (id.substringBefore('-')) {
            "vpc" -> "InvalidVpcID"
            "subnet" -> "InvalidSubnetID"
            "sg" -> "InvalidGroup"
            "igw" -> "InvalidInternetGatewayID"
            "rtb" -> "InvalidRouteTableID"
            "eni" -> "InvalidNetworkInterfaceID"
            else -> "InvalidResourceID"
        }

    private fun matches(
        resource: Resource,
        filters: List<Filter>,
    ): Boolean =
        filters.all { filter ->
            val name = filter.name()
            val value =
                when {
                    name.startsWith("tag:") -> resource.tags[name.removePrefix("tag:")]
                    name == "vpc-id" -> resource.vpcId
                    else -> resource.attrs[name] ?: error("InMemoryEc2 does not know the filter $name on ${resource.type}")
                }
            value in filter.values()
        }

    private fun find(
        type: String,
        ids: List<String>,
        filters: List<Filter>,
    ): List<Resource> {
        ids.firstOrNull { it !in resources }?.let { throw ec2Error("${codeFor(it)}.NotFound", "The ID '$it' does not exist") }
        return ofType(type).filter { (ids.isEmpty() || it.id in ids) && matches(it, filters) }
    }

    private fun answer(request: SdkRequest): Any? =
        vpcCalls(request) ?: gatewayCalls(request) ?: routeCalls(request) ?: groupCalls(request) ?: interfaceCalls(request)
            ?: templateCalls(request)

    private fun vpcCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeVpcsRequest -> {
                describe("DescribeVpcs")
                DescribeVpcsResponse.builder().vpcs(find("vpc", request.vpcIds(), request.filters()).map(::vpc)).build()
            }
            is CreateVpcRequest -> {
                val vpc = create("CreateVpc", "vpc", null, request.tagSpecifications())
                vpc.attrs["cidr"] = request.cidrBlock()
                seed("route-table", vpc.id, emptyMap(), mapOf("association.main" to "true"))
                seed("security-group", vpc.id, emptyMap(), mapOf("group-name" to "default"))
                CreateVpcResponse.builder().vpc(vpc(vpc)).build()
            }
            is ModifyVpcAttributeRequest -> ok(request) { on("ModifyVpcAttribute", request.vpcId()) }
            is DeleteVpcRequest -> ok(request) { deleteVpc(request.vpcId()) }
            is DescribeSubnetsRequest -> {
                describe("DescribeSubnets")
                DescribeSubnetsResponse.builder().subnets(find("subnet", request.subnetIds(), request.filters()).map(::subnet)).build()
            }
            is CreateSubnetRequest -> {
                val subnet = create("CreateSubnet", "subnet", request.vpcId(), request.tagSpecifications())
                subnet.attrs["cidr"] = request.cidrBlock()
                CreateSubnetResponse.builder().subnet(subnet(subnet)).build()
            }
            is ModifySubnetAttributeRequest -> ok(request) { on("ModifySubnetAttribute", request.subnetId()) }
            is DeleteSubnetRequest -> ok(request) { remove(on("DeleteSubnet", request.subnetId())) }
            is DescribeInstancesRequest -> {
                describe("DescribeInstances")
                DescribeInstancesResponse.builder().reservations(emptyList()).build()
            }
            is DescribeNatGatewaysRequest -> {
                describe("DescribeNatGateways")
                DescribeNatGatewaysResponse.builder().natGateways(emptyList()).build()
            }
            else -> null
        }

    private fun gatewayCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeInternetGatewaysRequest -> {
                describe("DescribeInternetGateways")
                val found = find("internet-gateway", request.internetGatewayIds(), request.filters())
                DescribeInternetGatewaysResponse.builder().internetGateways(found.map(::gateway)).build()
            }
            is CreateInternetGatewayRequest -> {
                val gateway = create("CreateInternetGateway", "internet-gateway", null, request.tagSpecifications())
                gateway.attrs["attachment.vpc-id"] = ""
                CreateInternetGatewayResponse.builder().internetGateway(gateway(gateway)).build()
            }
            is AttachInternetGatewayRequest ->
                ok(request) { on("AttachInternetGateway", request.internetGatewayId()).attrs["attachment.vpc-id"] = request.vpcId() }
            is DetachInternetGatewayRequest ->
                ok(request) { on("DetachInternetGateway", request.internetGatewayId()).attrs["attachment.vpc-id"] = "" }
            is DeleteInternetGatewayRequest -> ok(request) { remove(on("DeleteInternetGateway", request.internetGatewayId())) }
            else -> null
        }

    private fun routeCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeRouteTablesRequest -> {
                describe("DescribeRouteTables")
                val found = find("route-table", request.routeTableIds(), request.filters())
                DescribeRouteTablesResponse.builder().routeTables(found.map(::routeTable)).build()
            }
            is CreateTagsRequest -> ok(request) { createTags(request) }
            is CreateRouteRequest -> {
                on("CreateRoute", request.routeTableId()).attrs["route"] = request.gatewayId()
                CreateRouteResponse.builder().returnValue(true).build()
            }
            is DisassociateRouteTableRequest -> ok(request) { begin("DisassociateRouteTable") }
            is DeleteRouteTableRequest -> ok(request) { remove(on("DeleteRouteTable", request.routeTableId())) }
            else -> null
        }

    private fun groupCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeSecurityGroupsRequest -> {
                describe("DescribeSecurityGroups")
                val found = find("security-group", request.groupIds(), request.filters())
                DescribeSecurityGroupsResponse.builder().securityGroups(found.map(::securityGroup)).build()
            }
            is CreateSecurityGroupRequest -> {
                val group = create("CreateSecurityGroup", "security-group", request.vpcId(), request.tagSpecifications())
                group.attrs["group-name"] = request.groupName()
                group.egress += ALL_EGRESS
                CreateSecurityGroupResponse.builder().groupId(group.id).build()
            }
            is AuthorizeSecurityGroupIngressRequest -> {
                on("AuthorizeSecurityGroupIngress", request.groupId()).ingress += request.ipPermissions()
                AuthorizeSecurityGroupIngressResponse.builder().returnValue(true).build()
            }
            is RevokeSecurityGroupIngressRequest -> {
                on("RevokeSecurityGroupIngress", request.groupId()).ingress.removeAll(request.ipPermissions())
                RevokeSecurityGroupIngressResponse.builder().returnValue(true).build()
            }
            is RevokeSecurityGroupEgressRequest -> {
                on("RevokeSecurityGroupEgress", request.groupId()).egress.removeAll(request.ipPermissions())
                RevokeSecurityGroupEgressResponse.builder().returnValue(true).build()
            }
            is DeleteSecurityGroupRequest -> ok(request) { remove(on("DeleteSecurityGroup", request.groupId())) }
            else -> null
        }

    private fun interfaceCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeNetworkInterfacesRequest -> {
                describe("DescribeNetworkInterfaces")
                val found = find("network-interface", request.networkInterfaceIds(), request.filters())
                DescribeNetworkInterfacesResponse.builder().networkInterfaces(found.map(::networkInterface)).build()
            }
            is DeleteNetworkInterfaceRequest -> ok(request) { remove(on("DeleteNetworkInterface", request.networkInterfaceId())) }
            else -> null
        }

    private fun templateCalls(request: SdkRequest): Any? =
        when (request) {
            is DescribeLaunchTemplatesRequest -> {
                describe("DescribeLaunchTemplates")
                val found = find("launch-template", emptyList(), request.filters())
                DescribeLaunchTemplatesResponse.builder().launchTemplates(found.map(::launchTemplate)).build()
            }
            is CreateLaunchTemplateRequest -> createLaunchTemplate(request)
            is DeleteLaunchTemplateRequest -> ok(request) { deleteLaunchTemplate(request.launchTemplateName()) }
            else -> null
        }

    private fun createTags(request: CreateTagsRequest) {
        begin("CreateTags")
        val tags = request.tags().associate { it.key() to it.value() }
        request.resources().forEach { id ->
            val resource = resources[id] ?: throw ec2Error("${codeFor(id)}.NotFound", "The ID '$id' does not exist")
            calls.add(AwsCall("ec2:CreateTags", arn(resource), resourceTags(resource.tags) + requestTags(tags)))
            resource.tags += tags
        }
    }

    private fun deleteLaunchTemplate(name: String) {
        val template = ofType("launch-template").firstOrNull { it.attrs["launch-template-name"] == name }
        if (template == null) {
            begin("DeleteLaunchTemplate")
            throw ec2Error("InvalidLaunchTemplateName.NotFoundException", "No launch template named $name")
        }
        remove(on("DeleteLaunchTemplate", template.id))
    }

    /** The template data's own tag specifications, by resource type, as the last create sent them. */
    var launchTemplateData: List<TagSpecification> = emptyList()
        private set

    private fun createLaunchTemplate(request: CreateLaunchTemplateRequest): CreateLaunchTemplateResponse {
        val template = create("CreateLaunchTemplate", "launch-template", null, request.tagSpecifications())
        template.attrs["launch-template-name"] = request.launchTemplateName()
        launchTemplateData =
            request.launchTemplateData().tagSpecifications().map {
                TagSpecification
                    .builder()
                    .resourceType(it.resourceTypeAsString())
                    .tags(
                        it.tags().map { t ->
                            Tag
                                .builder()
                                .key(t.key())
                                .value(t.value())
                                .build()
                        },
                    ).build()
            }
        return CreateLaunchTemplateResponse.builder().launchTemplate(launchTemplate(template)).build()
    }

    private fun deleteVpc(vpcId: String) {
        val vpc = on("DeleteVpc", vpcId)
        val left = resources.values.filter { it.vpcId == vpcId && !(it.type == "route-table" || it.attrs["group-name"] == "default") }
        if (left.isNotEmpty()) {
            throw ec2Error(
                "DependencyViolation",
                "The vpc '$vpcId' has dependencies and cannot be deleted: ${left.map { it.id }}",
            )
        }
        resources.values.removeIf { it.vpcId == vpcId }
        remove(vpc)
    }

    private fun remove(resource: Resource) {
        resources -= resource.id
    }

    /** Runs [effect], then answers [request] with its empty response, built by the SDK's own builder. */
    private fun ok(
        request: SdkRequest,
        effect: () -> Unit,
    ): Any {
        effect()
        val responseType = Class.forName(request.javaClass.name.removeSuffix("Request") + "Response")
        return (responseType.getMethod("builder").invoke(null) as SdkBuilder<*, *>).build()
    }

    private fun ec2Error(
        code: String,
        message: String,
    ): Ec2Exception =
        Ec2Exception
            .builder()
            .awsErrorDetails(
                AwsErrorDetails
                    .builder()
                    .errorCode(code)
                    .errorMessage(message)
                    .build(),
            ).message(message)
            .statusCode(STATUS_BAD_REQUEST)
            .build() as Ec2Exception

    private fun sdkTags(resource: Resource): List<Tag> =
        resource.tags.map {
            Tag
                .builder()
                .key(it.key)
                .value(it.value)
                .build()
        }

    private fun vpc(resource: Resource): Vpc =
        Vpc
            .builder()
            .vpcId(resource.id)
            .cidrBlock(resource.attrs["cidr"])
            .tags(sdkTags(resource))
            .build()

    private fun subnet(resource: Resource): Subnet =
        Subnet
            .builder()
            .subnetId(resource.id)
            .vpcId(resource.vpcId)
            .cidrBlock(resource.attrs["cidr"])
            .tags(sdkTags(resource))
            .build()

    private fun gateway(resource: Resource): InternetGateway {
        val attached = resource.attrs["attachment.vpc-id"].orEmpty()
        val attachments =
            if (attached.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    InternetGatewayAttachment
                        .builder()
                        .vpcId(attached)
                        .state("available")
                        .build(),
                )
            }
        return InternetGateway
            .builder()
            .internetGatewayId(resource.id)
            .attachments(attachments)
            .tags(sdkTags(resource))
            .build()
    }

    private fun routeTable(resource: Resource): RouteTable {
        val routes =
            resource.attrs["route"]
                ?.let {
                    listOf(
                        Route
                            .builder()
                            .destinationCidrBlock("0.0.0.0/0")
                            .gatewayId(it)
                            .build(),
                    )
                }.orEmpty()
        return RouteTable
            .builder()
            .routeTableId(resource.id)
            .vpcId(resource.vpcId)
            .associations(RouteTableAssociation.builder().main(resource.attrs["association.main"] == "true").build())
            .routes(routes)
            .tags(sdkTags(resource))
            .build()
    }

    private fun securityGroup(resource: Resource): SecurityGroup =
        SecurityGroup
            .builder()
            .groupId(resource.id)
            .groupName(resource.attrs["group-name"])
            .vpcId(resource.vpcId)
            .ipPermissions(resource.ingress)
            .ipPermissionsEgress(resource.egress)
            .tags(sdkTags(resource))
            .build()

    private fun networkInterface(resource: Resource): NetworkInterface =
        NetworkInterface
            .builder()
            .networkInterfaceId(resource.id)
            .vpcId(resource.vpcId)
            .status(resource.attrs["status"])
            .tagSet(sdkTags(resource))
            .build()

    private fun launchTemplate(resource: Resource): LaunchTemplate =
        LaunchTemplate
            .builder()
            .launchTemplateId(resource.id)
            .launchTemplateName(resource.attrs["launch-template-name"])
            .tags(sdkTags(resource))
            .build()

    companion object {
        private const val STATUS_BAD_REQUEST = 400

        /** The egress rule EC2 gives every new security group. */
        val ALL_EGRESS: IpPermission =
            IpPermission
                .builder()
                .ipProtocol("-1")
                .ipRanges(IpRange.builder().cidrIp("0.0.0.0/0").build())
                .build()
        private val PREFIX =
            mapOf(
                "vpc" to "vpc",
                "subnet" to "subnet",
                "internet-gateway" to "igw",
                "route-table" to "rtb",
                "security-group" to "sg",
                "network-interface" to "eni",
                "launch-template" to "lt",
            )
    }
}
