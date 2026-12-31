package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.eks.eksInfrastructure
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.ProviderErrorKind
import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.services.ec2.model.Ec2Exception
import software.amazon.awssdk.services.eks.model.EksException
import java.io.File

/**
 * `down` lets EKS settle before it deletes, counts what is not there as removed, and, when a step
 * fails, skips only the steps that depend on it. Each case is one [EksScenarios] state.
 */
class EksDownResumeTest {
    @TempDir
    lateinit var dir: File

    private fun rig(scenario: EksScenario): EksRig = EksRig(dir).also(scenario.arrange)

    private val nodeGroup = "EKS node group ${EksRig.NODE_GROUP}"
    private val cluster = "EKS cluster ${EksRig.CLUSTER}"
    private val template = "launch template ${EksRig.NODE_GROUP}"
    private val nodeRole = "IAM role ${EksRig.NODE_ROLE}"
    private val clusterRole = "IAM role ${EksRig.CLUSTER_ROLE}"
    private val vpc = "VPC vpc-1"
    private val orphanCidr = mapOf("cidr" to "10.9.0.0/16")

    @Test
    fun `down after an up removes every resource`() {
        val rig = rig(EksScenarios.DOWN_AFTER_UP)

        val outcome = rig.down()

        assertThat(outcome.removed).containsExactly(nodeGroup, cluster, template, nodeRole, clusterRole, vpc)
        assertThat(outcome.remaining).isEmpty()
        assertThat(rig.iam.roles).isEmpty()
        assertThat(rig.ec2.ofType("launch-template")).isEmpty()
        assertThat(rig.ec2.ofType("vpc")).isEmpty()
    }

    @Test
    fun `a node group that is creating is deleted only after a describe sees it active`() {
        val rig = rig(EksScenarios.DOWN_NODE_GROUP_CREATING)

        val outcome = rig.down()

        assertThat(outcome.remaining).isEmpty()
        val beforeDelete = rig.log.subList(0, rig.log.indexOf("DeleteNodegroup"))
        assertThat(beforeDelete.count { it == "DescribeNodegroup" }).isEqualTo(2)
        assertThat(beforeDelete.last()).isEqualTo("DescribeNodegroup")
    }

    @Test
    fun `a cluster that is updating is waited out before the node group delete`() {
        val rig = rig(EksScenarios.DOWN_CLUSTER_UPDATING)

        val outcome = rig.down()

        assertThat(outcome.remaining).isEmpty()
        val beforeDelete = rig.log.subList(0, rig.log.indexOf("DeleteNodegroup"))
        assertThat(beforeDelete.count { it == "DescribeCluster" }).isEqualTo(2)
    }

    @Test
    fun `a cluster and node group that are not there count as removed`() {
        val rig = rig(EksScenarios.DOWN_EKS_GONE)

        val outcome = rig.down()

        assertThat(outcome.remaining).isEmpty()
        assertThat(outcome.removed).contains(nodeGroup, cluster)
        assertThat(rig.log).doesNotContain("DeleteNodegroup", "DeleteCluster")
    }

    @Test
    fun `a failed node group delete leaves every dependent step untried and the record kept`() {
        val rig = rig(EksScenarios.DOWN_NODE_GROUP_DELETE_FAILS)

        val outcome = rig.down()

        assertThat(rig.log).doesNotContain("DeleteCluster", "DeleteLaunchTemplate", "DeleteRole", "DeleteVpc")
        assertThat(outcome.removed).isEmpty()
        assertThat(outcome.remaining).hasSize(6)
        assertThat(outcome.remaining[0]).startsWith("$nodeGroup: ").contains("node group delete refused")
        assertThat(outcome.remaining.drop(1).map { it.substringBefore(" (not tried") })
            .containsExactly(cluster, template, nodeRole, clusterRole, vpc)
        assertThat(
            rig.stateManager
                .load()
                .eksInfrastructure
                ?.vpcId,
        ).isEqualTo("vpc-1")
    }

    @Test
    fun `a failed launch template delete leaves only the template`() {
        val rig = rig(EksScenarios.DOWN_TEMPLATE_DELETE_FAILS)

        val outcome = rig.down()

        assertThat(outcome.remaining).singleElement().asString().startsWith("$template: ")
        assertThat(outcome.removed).containsExactly(nodeGroup, cluster, nodeRole, clusterRole, vpc)
    }

    @Test
    fun `a failed cluster delete keeps the cluster role and the VPC and removes the rest`() {
        val rig = rig(EksScenarios.DOWN_CLUSTER_DELETE_FAILS)

        val outcome = rig.down()

        assertThat(outcome.removed).containsExactly(nodeGroup, template, nodeRole)
        assertThat(outcome.remaining.map { it.substringBefore(":").substringBefore(" (not tried") })
            .containsExactly(cluster, clusterRole, vpc)
        assertThat(rig.iam.roles.keys).containsExactly(EksRig.CLUSTER_ROLE)
    }

    @Test
    fun `a dry run lists what exists and deletes nothing`() {
        val rig = rig(EksScenarios.DOWN_AFTER_UP)

        val outcome = rig.down(dryRun = true)

        assertThat(outcome.removed).containsExactly(nodeGroup, cluster, template, nodeRole, clusterRole, vpc)
        assertThat(rig.log.filter { it.startsWith("Delete") || it.startsWith("Detach") }).isEmpty()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("describeFailures")
    fun `a dry run reports a describe that fails in the outcome and still lists the rest`(
        case: String,
        failure: EksException,
        deniedEvents: Int,
    ) {
        val rig = rig(EksScenarios.DOWN_AFTER_UP)
        rig.eks.failNext("DescribeNodegroup", failure)

        val outcome = rig.down(dryRun = true)

        assertThat(outcome.remaining)
            .describedAs(case)
            .singleElement()
            .asString()
            .startsWith("$nodeGroup: ")
        assertThat(outcome.removed).describedAs(case).containsExactly(cluster, template, nodeRole, clusterRole, vpc)
        val denied = rig.events.filterIsInstance<Event.Command.ProviderError>().filter { it.kind == ProviderErrorKind.PERMISSION_DENIED }
        assertThat(denied).describedAs(case).hasSize(deniedEvents)
        assertThat(denied.map { it.remedy }).allSatisfy { assertThat(it).contains(AWSPolicy.UserIAM.EKS_POLICY) }
    }

    @Test
    fun `a VPC that cannot be deleted does not stop the other VPC`() {
        val rig = rig(EksScenarios.DOWN_AFTER_UP)
        rig.ec2.seed("vpc", null, mapOf(Constants.Vpc.CLUSTER_ID_TAG_KEY to EksRig.CLUSTER_ID), orphanCidr, id = "vpc-orphan")
        rig.ec2.failNext("DeleteVpc", Ec2Exception.builder().message("vpc delete refused").build() as Ec2Exception)

        val outcome = rig.down()

        assertThat(outcome.remaining)
            .singleElement()
            .asString()
            .startsWith("$vpc: ")
            .contains("vpc delete refused")
        assertThat(outcome.removed).containsExactly(nodeGroup, cluster, template, nodeRole, clusterRole, "VPC vpc-orphan")
        assertThat(rig.ec2.ofType("vpc").map { it.id }).containsExactly("vpc-1")
    }

    @Test
    fun `a VPC tagged with the cluster id but never recorded is removed too`() {
        val rig = EksRig(dir)
        rig.ec2.seed("vpc", null, mapOf(Constants.Vpc.CLUSTER_ID_TAG_KEY to EksRig.CLUSTER_ID), orphanCidr, id = "vpc-orphan")
        rig.ec2.seed("vpc", null, mapOf(Constants.Vpc.CLUSTER_ID_TAG_KEY to "another-cluster"), orphanCidr, id = "vpc-other")

        val outcome = rig.down()

        assertThat(outcome.removed).contains("VPC vpc-orphan")
        assertThat(rig.ec2.ofType("vpc").map { it.id }).containsExactly("vpc-other")
    }

    companion object {
        private fun eksError(
            code: String,
            status: Int,
        ): EksException =
            EksException
                .builder()
                .awsErrorDetails(
                    AwsErrorDetails
                        .builder()
                        .serviceName("eks")
                        .errorCode(code)
                        .errorMessage("refused by the test")
                        .build(),
                ).statusCode(status)
                .message("refused by the test")
                .build() as EksException

        @JvmStatic
        fun describeFailures(): List<Arguments> =
            listOf(
                Arguments.of("an access-denied describe", eksError("AccessDeniedException", 403), 1),
                Arguments.of("a describe that fails another way", eksError("ServiceUnavailableException", 503), 0),
            )
    }
}
