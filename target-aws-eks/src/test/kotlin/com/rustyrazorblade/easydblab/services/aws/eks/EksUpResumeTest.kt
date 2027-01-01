package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import com.rustyrazorblade.easydblab.providers.aws.eks.EksStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import software.amazon.awssdk.services.eks.model.InvalidParameterException
import software.amazon.awssdk.services.eks.model.UnsupportedAvailabilityZoneException
import java.io.File

/**
 * A second `up` resumes from whatever AWS holds: it makes only what is missing, waits for what is
 * being made, and fails with the next step when a resource failed. Each case is one
 * [EksScenarios] state on a recording EKS that refuses what EKS refuses.
 */
class EksUpResumeTest {
    @TempDir
    lateinit var dir: File

    private fun rig(scenario: EksScenario): EksRig = EksRig(dir).also(scenario.arrange)

    private val creates =
        listOf("CreateCluster", "CreateNodegroup", "CreateAccessEntry", "UpdateClusterConfig", "CreateRole", "AttachRolePolicy")

    @Test
    fun `a first up makes every resource and returns the cluster's access`() {
        val rig = rig(EksScenarios.FIRST_UP)

        val access = rig.provisioning.provision()

        assertThat(access.endpoint).isEqualTo(RecordingEksApi.ENDPOINT)
        assertThat(access.caData).isEqualTo(RecordingEksApi.CA_DATA)
        assertThat(access.nodeCount).isEqualTo(3)
        assertThat(access.bootstrapToken()).isEqualTo("k8s-aws-v1.token-for-${EksRig.CLUSTER}")
        assertThat(rig.eks.count("CreateCluster")).isEqualTo(1)
        assertThat(rig.eks.count("CreateNodegroup")).isEqualTo(1)
        assertThat(rig.iam.roles.keys).containsExactlyInAnyOrder(EksRig.CLUSTER_ROLE, EksRig.NODE_ROLE)
        assertThat(
            rig.iam.roles
                .getValue(EksRig.NODE_ROLE)
                .attached,
        ).containsExactlyInAnyOrderElementsOf(EksConstants.NODE_ROLE_POLICIES)
    }

    @Test
    fun `with everything active, up makes nothing`() {
        val rig = rig(EksScenarios.ALL_ACTIVE)

        rig.provisioning.provision()

        assertThat(rig.log).doesNotContainAnyElementsOf(creates)
    }

    @Test
    fun `a cluster that is creating is waited for, not made again`() {
        val rig = rig(EksScenarios.CLUSTER_CREATING)

        rig.provisioning.provision()

        assertThat(rig.eks.count("CreateCluster")).isZero()
        assertThat(rig.log.takeWhile { it != "CreateNodegroup" }.count { it == "DescribeCluster" }).isEqualTo(3)
    }

    @Test
    fun `a failed cluster fails up with its health issues and names down`() {
        val rig = rig(EksScenarios.CLUSTER_FAILED)

        assertThatThrownBy { rig.provisioning.provision() }
            .hasMessageContaining("ClusterUnreachable: the subnets have no route")
            .hasMessageContaining("'down'")
        assertThat(rig.eks.count("CreateNodegroup")).isZero()
    }

    @Test
    fun `a node group that failed to be made is deleted, waited out, and made again`() {
        val rig = rig(EksScenarios.NODE_GROUP_CREATE_FAILED)

        rig.provisioning.provision()

        val deleteAt = rig.log.indexOf("DeleteNodegroup")
        val createAt = rig.log.indexOf("CreateNodegroup")
        assertThat(deleteAt).isNotNegative()
        assertThat(createAt).isGreaterThan(deleteAt)
        assertThat(rig.eks.nodegroup.state).isEqualTo(EksStatus.ACTIVE)
    }

    @Test
    fun `a missing node group is the only resource made`() {
        val rig = rig(EksScenarios.NODE_GROUP_MISSING)

        rig.provisioning.provision()

        assertThat(rig.log.filter { it in creates }).containsExactly("CreateNodegroup")
    }

    @Test
    fun `a node role policy that was detached is attached again`() {
        val rig = rig(EksScenarios.NODE_POLICY_DETACHED)

        rig.provisioning.provision()

        assertThat(
            rig.iam.roles
                .getValue(EksRig.NODE_ROLE)
                .attached,
        ).containsExactlyInAnyOrderElementsOf(EksConstants.NODE_ROLE_POLICIES)
        assertThat(rig.log.filter { it in creates }).containsExactly("AttachRolePolicy")
    }

    @Test
    fun `a changed caller address updates the endpoint and waits for the update before up returns`() {
        val rig = rig(EksScenarios.CALLER_IP_CHANGED)

        rig.provisioning.provision()

        assertThat(rig.eks.publicAccessCidrs).containsExactly(EksScenarios.NEW_CALLER_CIDR)
        val updateAt = rig.log.indexOf("UpdateClusterConfig")
        assertThat(rig.log.subList(updateAt + 1, rig.log.size).takeWhile { it == "DescribeUpdate" }).hasSize(2)
        assertThat(rig.eks.update.state).isEqualTo(EksStatus.UPDATE_SUCCESSFUL)
    }

    @Test
    fun `a caller with no access entry is given one`() {
        val rig = rig(EksScenarios.NO_ACCESS_ENTRY)

        rig.provisioning.provision()

        assertThat(rig.eks.accessEntries).containsExactly(rig.eks.callerArn)
        assertThat(rig.eks.clusterAdmins).containsExactly(rig.eks.callerArn)
    }

    @Test
    fun `an access entry an earlier up left without its policy gets the cluster admin policy`() {
        val rig = rig(EksScenarios.ACCESS_ENTRY_WITHOUT_POLICY)

        rig.provisioning.provision()

        assertThat(rig.log).doesNotContain("CreateAccessEntry")
        assertThat(rig.eks.clusterAdmins).containsExactly(rig.eks.callerArn)
    }

    @Test
    fun `a create that IAM has not yet spread the role for is retried and succeeds`() {
        val rig = rig(EksScenarios.ROLE_PROPAGATION)

        rig.provisioning.provision()

        assertThat(rig.eks.count("CreateCluster")).isEqualTo(2)
        assertThat(rig.eks.count("CreateNodegroup")).isEqualTo(2)
        assertThat(rig.eks.nodegroup.state).isEqualTo(EksStatus.ACTIVE)
    }

    @Test
    fun `another invalid parameter is not retried`() {
        val rig = EksRig(dir)
        rig.eks.failNext("CreateCluster", InvalidParameterException.builder().message("The subnet is not in a supported zone").build())

        assertThatThrownBy { rig.provisioning.provision() }.isInstanceOf(InvalidParameterException::class.java)
        assertThat(rig.eks.count("CreateCluster")).isEqualTo(1)
    }

    @Test
    fun `an unsupported zone fails naming the zones EKS takes and the azs option`() {
        val rig = EksRig(dir)
        rig.eks.failNext(
            "CreateCluster",
            UnsupportedAvailabilityZoneException
                .builder()
                .message("us-west-2d does not have sufficient capacity")
                .validZones("us-west-2a", "us-west-2b")
                .build(),
        )

        assertThatThrownBy { rig.provisioning.provision() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("us-west-2d")
            .hasMessageContaining("us-west-2a, us-west-2b")
            .hasMessageContaining("--azs")
    }
}
