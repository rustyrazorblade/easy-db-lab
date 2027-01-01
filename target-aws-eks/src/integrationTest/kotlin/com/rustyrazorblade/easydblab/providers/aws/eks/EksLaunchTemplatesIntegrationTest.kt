package com.rustyrazorblade.easydblab.providers.aws.eks

import com.rustyrazorblade.easydblab.LocalStackClients
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.DescribeLaunchTemplateVersionsRequest
import software.amazon.awssdk.services.ec2.model.DescribeLaunchTemplatesRequest
import software.amazon.awssdk.services.ec2.model.Filter
import software.amazon.awssdk.services.ec2.model.LaunchTemplate
import software.amazon.awssdk.services.ec2.model.ResourceType
import java.util.UUID

/**
 * [EksLaunchTemplates] against LocalStack EC2: the template carries the cluster's tags itself
 * and in a tag specification for each resource a node's launch makes (instance, volume, network
 * interface), so EKS's nodes carry them; `ensure` twice makes one template; and `delete` removes it,
 * a missing template included.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EksLaunchTemplatesIntegrationTest {
    private lateinit var ec2: Ec2Client
    private lateinit var templates: EksLaunchTemplates

    private val tags = mapOf("ClusterId" to "lt-cluster", "Owner" to "owner@example.com", "easy_cass_lab" to "1")

    @BeforeAll
    fun setupClients() {
        ec2 = LocalStackClients.ec2Client()
        templates = EksLaunchTemplates(ec2)
    }

    @AfterAll
    fun closeClients() {
        ec2.close()
    }

    private fun newName(): String = "edl-eks-lt-${UUID.randomUUID().toString().take(8)}-db"

    private fun templatesNamed(name: String): List<LaunchTemplate> =
        ec2
            .describeLaunchTemplates(
                DescribeLaunchTemplatesRequest
                    .builder()
                    .filters(
                        Filter
                            .builder()
                            .name("launch-template-name")
                            .values(name)
                            .build(),
                    ).build(),
            ).launchTemplates()
            .filter { it.launchTemplateName() == name }

    /** The tags of each tag specification in the template's one version, by resource type. */
    private fun launchTags(name: String): Map<ResourceType, Map<String, String>> =
        ec2
            .describeLaunchTemplateVersions(DescribeLaunchTemplateVersionsRequest.builder().launchTemplateName(name).build())
            .launchTemplateVersions()
            .single()
            .launchTemplateData()
            .tagSpecifications()
            .associate { spec -> spec.resourceType() to spec.tags().associate { it.key() to it.value() } }

    @Test
    fun `ensure tags the template and each resource a node launch makes, once`() {
        val name = newName()

        templates.ensure(name, tags)
        templates.ensure(name, tags)

        val made = templatesNamed(name)
        assertThat(made).hasSize(1)
        assertThat(made.single().tags().associate { it.key() to it.value() }).containsAllEntriesOf(tags)
        // LocalStack copies the template's own tag specification into its launch data; EC2 does
        // not, and refuses a launch-template entry there, so that copy is not the adapter's.
        assertThat(launchTags(name) - ResourceType.LAUNCH_TEMPLATE)
            .containsOnlyKeys(ResourceType.INSTANCE, ResourceType.VOLUME, ResourceType.NETWORK_INTERFACE)
            .allSatisfy { _, launched -> assertThat(launched).isEqualTo(tags) }

        templates.delete(name)
    }

    @Test
    fun `delete removes the template, and deleting a missing one does not throw`() {
        val name = newName()
        templates.ensure(name, tags)
        assertThat(templates.exists(name)).isTrue()

        templates.delete(name)

        assertThat(templates.exists(name)).isFalse()
        assertThatCode { templates.delete(name) }.doesNotThrowAnyException()
    }
}
