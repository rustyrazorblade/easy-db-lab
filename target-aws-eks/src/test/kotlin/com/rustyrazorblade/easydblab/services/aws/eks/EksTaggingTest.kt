package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Every resource `up` creates carries the user's tags and the tags `down` and the leak check find it
 * by: the marker tags, the cluster id and the owner. The test runs a whole `up` on the SDK adapters,
 * so it reads the tags off the requests AWS would get. A user tag never replaces one of ours.
 */
class EksTaggingTest {
    @TempDir
    lateinit var dir: File

    private companion object {
        val USER_TAGS = mapOf("team" to "lab", EksConstants.OWNER_TAG_KEY to "someone-else", Constants.Vpc.CLUSTER_ID_TAG_KEY to "other")
        val EXPECTED: Map<String, String> =
            mapOf("team" to "lab") +
                Constants.Vpc.MARKER_TAGS +
                mapOf(Constants.Vpc.CLUSTER_ID_TAG_KEY to EksRig.CLUSTER_ID, EksConstants.OWNER_TAG_KEY to EksRig.OWNER)
    }

    private val world by lazy { SdkEksWorld(dir, EksRig.DEFAULT_INIT.copy(tags = USER_TAGS)).also { it.upAlreadyRan() } }

    @Test
    fun `the cluster, the node group and both roles carry every tag`() {
        val created =
            mapOf(
                "cluster" to world.eks.clusterSpec?.tags,
                "node group" to world.eks.nodegroupSpec?.tags,
                "cluster role" to world.iam.roles[EksRig.CLUSTER_ROLE]?.tags,
                "node role" to world.iam.roles[EksRig.NODE_ROLE]?.tags,
            )

        assertThat(created).allSatisfy { _, tags -> assertThat(tags).containsAllEntriesOf(EXPECTED) }
    }

    @Test
    fun `the launch template carries every tag and passes them to each instance, volume and network interface`() {
        val template = world.ec2.ofType("launch-template").single()
        val onLaunch =
            world.ec2.launchTemplateData.associate { spec ->
                spec.resourceTypeAsString() to
                    spec.tags().associate { it.key() to it.value() }
            }

        assertThat(template.tags).containsAllEntriesOf(EXPECTED)
        assertThat(onLaunch.keys).containsExactlyInAnyOrder("instance", "volume", "network-interface")
        assertThat(onLaunch).allSatisfy { _, tags -> assertThat(tags).containsAllEntriesOf(EXPECTED) }
    }
}
