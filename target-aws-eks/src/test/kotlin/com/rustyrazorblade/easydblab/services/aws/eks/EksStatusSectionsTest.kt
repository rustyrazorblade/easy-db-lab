package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.providers.aws.eks.EksStatus
import com.rustyrazorblade.easydblab.services.lifecycle.StatusSection
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The EKS sections of `status`: what EKS reports now for the recorded cluster and node group, not
 * what the state file says, and one line, with no AWS call, before anything is recorded.
 */
class EksStatusSectionsTest {
    @TempDir
    lateinit var dir: File

    private fun lines(
        sections: List<StatusSection>,
        title: String,
    ): List<String> = sections.single { it.title == title }.lines

    @Test
    fun `a ready cluster shows the cluster, the node group and the VPC as EKS reports them`() {
        val rig = EksRig(dir)
        rig.upAlreadyRan()

        val sections = EksStatusSections { rig.eks }.sections(rig.stateManager.load())

        assertThat(sections.map { it.title }).containsExactly("EKS cluster", "EKS node group", "Network")
        assertThat(lines(sections, "EKS cluster")).containsExactly(
            "Name: ${EksRig.CLUSTER}",
            "Status: ${EksStatus.ACTIVE}",
            "Version: ${RecordingEksApi.VERSION}",
            "Support: STANDARD",
            "Endpoint: ${RecordingEksApi.ENDPOINT}",
        )
        assertThat(lines(sections, "EKS node group")).containsExactly(
            "Name: ${EksRig.NODE_GROUP}",
            "Status: ${EksStatus.ACTIVE}",
            "Desired size: 3",
            "Instance type: m5.xlarge",
        )
        assertThat(lines(sections, "Network")).containsExactly("VPC: vpc-1")
    }

    @Test
    fun `a cluster still being made shows its status, and the node group as not found`() {
        val rig = EksRig(dir)
        rig.ec2.failNext("ModifyVpcAttribute", IllegalStateException("stop after the names are recorded"))
        runCatching { rig.provisioning.provision() }
        rig.eks.cluster.rescript(listOf(EksStatus.CREATING))

        val sections = EksStatusSections { rig.eks }.sections(rig.stateManager.load())

        assertThat(lines(sections, "EKS cluster")).contains("Status: ${EksStatus.CREATING}")
        assertThat(lines(sections, "EKS node group")).containsExactly("Name: ${EksRig.NODE_GROUP}", "Status: not found")
    }

    @Test
    fun `before up has recorded anything, status shows one line and makes no AWS call`() {
        val rig = EksRig(dir)

        val sections = EksStatusSections { error("status made an AWS call") }.sections(rig.stateManager.load())

        assertThat(sections).containsExactly(StatusSection("EKS", listOf(EksStatusSections.NOTHING_RECORDED)))
    }
}
