package com.rustyrazorblade.easydblab.providers.aws.eks

import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.CreateLaunchTemplateRequest
import software.amazon.awssdk.services.ec2.model.DeleteLaunchTemplateRequest
import software.amazon.awssdk.services.ec2.model.DescribeLaunchTemplatesRequest
import software.amazon.awssdk.services.ec2.model.Ec2Exception
import software.amazon.awssdk.services.ec2.model.Filter
import software.amazon.awssdk.services.ec2.model.LaunchTemplateTagSpecificationRequest
import software.amazon.awssdk.services.ec2.model.RequestLaunchTemplateData
import software.amazon.awssdk.services.ec2.model.ResourceType
import software.amazon.awssdk.services.ec2.model.Tag
import software.amazon.awssdk.services.ec2.model.TagSpecification

/**
 * The launch template of an EKS node group. It holds no image and no instance type, which the
 * node group sets; it exists only to carry the cluster's tags to the instances, volumes and network
 * interfaces the node group starts, which EKS does not tag from the node group's own tags.
 */
interface EksLaunchTemplates {
    /** Makes the template [name] with [tags] on itself and on what it starts, unless it exists. */
    fun ensure(
        name: String,
        tags: Map<String, String>,
    )

    /** Whether the template [name] exists. */
    fun exists(name: String): Boolean

    /** Deletes the template [name]; a template that is gone counts as deleted. */
    fun delete(name: String)
}

/** [EksLaunchTemplates] on EC2. */
class Ec2EksLaunchTemplates(
    private val ec2: Ec2Client,
) : EksLaunchTemplates {
    private companion object {
        const val NOT_FOUND = "InvalidLaunchTemplateName.NotFoundException"
        const val NAME_FILTER = "launch-template-name"

        /** The resources a node's launch carries the tags to. */
        val TAGGED_ON_LAUNCH = listOf(ResourceType.INSTANCE, ResourceType.VOLUME, ResourceType.NETWORK_INTERFACE)
    }

    override fun ensure(
        name: String,
        tags: Map<String, String>,
    ) {
        if (exists(name)) return
        val ec2Tags =
            tags.map { (key, value) ->
                Tag
                    .builder()
                    .key(key)
                    .value(value)
                    .build()
            }
        val data =
            RequestLaunchTemplateData
                .builder()
                .tagSpecifications(
                    TAGGED_ON_LAUNCH.map { type ->
                        LaunchTemplateTagSpecificationRequest
                            .builder()
                            .resourceType(type)
                            .tags(ec2Tags)
                            .build()
                    },
                ).build()
        ec2.createLaunchTemplate(
            CreateLaunchTemplateRequest
                .builder()
                .launchTemplateName(name)
                .launchTemplateData(data)
                .tagSpecifications(
                    TagSpecification
                        .builder()
                        .resourceType(ResourceType.LAUNCH_TEMPLATE)
                        .tags(ec2Tags)
                        .build(),
                ).build(),
        )
    }

    override fun exists(name: String): Boolean =
        ec2
            .describeLaunchTemplates(
                DescribeLaunchTemplatesRequest
                    .builder()
                    .filters(
                        Filter
                            .builder()
                            .name(NAME_FILTER)
                            .values(name)
                            .build(),
                    ).build(),
            ).launchTemplates()
            .any { it.launchTemplateName() == name }

    override fun delete(name: String) {
        try {
            ec2.deleteLaunchTemplate(DeleteLaunchTemplateRequest.builder().launchTemplateName(name).build())
        } catch (e: Ec2Exception) {
            if (e.awsErrorDetails()?.errorCode() != NOT_FOUND) throw e
        }
    }
}
