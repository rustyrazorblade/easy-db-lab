package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * The IAM policies EKS profile setup offers allow every call the EKS target makes.
 *
 * Each [EksScenarios] case runs on the real SDK adapters ([EksRig]), which record every call
 * as IAM authorizes it: the action, the resource ARN, and the condition keys. [IamPolicyEvaluator]
 * then checks each call against the EC2, IAM and EKS policies with the account and tag
 * placeholders filled. The union of the actions across the scenarios is pinned, so a call that
 * appears or disappears is seen here, and the narrowed cleanup statements are proved to allow the
 * deletes of what EKS makes.
 */
class EksPolicyCoverageTest {
    @TempDir
    lateinit var dir: File

    companion object {
        private val evaluator =
            IamPolicyEvaluator(AWSPolicy.UserIAM.load(InMemoryIam.ACCOUNT, AWSPolicy.UserIAM.EKS_SETUP_NAMES).map { it.body })

        /**
         * The EKS policy alone.  The shared `EasyDBLabIAM` policy, which the VM target also uses,
         * allows `iam:AttachRolePolicy` on any role, so only the EKS policy's own limits can be
         * checked against a role policy.
         */
        private val eksPolicy =
            IamPolicyEvaluator(
                AWSPolicy.UserIAM.load(InMemoryIam.ACCOUNT, listOf(AWSPolicy.UserIAM.EKS_POLICY)).map { it.body },
            )

        /** Every action the EKS target's `up` and `down` make, across all the scenarios. */
        private val EXPECTED_ACTIONS =
            listOf(
                "eks:CreateCluster",
                "eks:DescribeCluster",
                "eks:DeleteCluster",
                "eks:UpdateClusterConfig",
                "eks:DescribeUpdate",
                "eks:CreateNodegroup",
                "eks:DescribeNodegroup",
                "eks:DeleteNodegroup",
                "eks:TagResource",
                "eks:DescribeAccessEntry",
                "eks:CreateAccessEntry",
                "eks:AssociateAccessPolicy",
                "sts:GetCallerIdentity",
                "iam:GetRole",
                "iam:CreateRole",
                "iam:TagRole",
                "iam:ListAttachedRolePolicies",
                "iam:AttachRolePolicy",
                "iam:DetachRolePolicy",
                "iam:ListRolePolicies",
                "iam:ListInstanceProfilesForRole",
                "iam:RemoveRoleFromInstanceProfile",
                "iam:DeleteRole",
                "iam:PassRole",
                "iam:CreateServiceLinkedRole",
                "ec2:DescribeLaunchTemplates",
                "ec2:CreateLaunchTemplate",
                "ec2:DeleteLaunchTemplate",
                "ec2:CreateTags",
                "ec2:DescribeVpcs",
                "ec2:CreateVpc",
                "ec2:ModifyVpcAttribute",
                "ec2:DeleteVpc",
                "ec2:DescribeSubnets",
                "ec2:CreateSubnet",
                "ec2:ModifySubnetAttribute",
                "ec2:DeleteSubnet",
                "ec2:DescribeInternetGateways",
                "ec2:CreateInternetGateway",
                "ec2:AttachInternetGateway",
                "ec2:DetachInternetGateway",
                "ec2:DeleteInternetGateway",
                "ec2:DescribeRouteTables",
                "ec2:CreateRoute",
                "ec2:DescribeSecurityGroups",
                "ec2:CreateSecurityGroup",
                "ec2:AuthorizeSecurityGroupIngress",
                "ec2:RevokeSecurityGroupIngress",
                "ec2:RevokeSecurityGroupEgress",
                "ec2:DeleteSecurityGroup",
                "ec2:DescribeNetworkInterfaces",
                "ec2:DeleteNetworkInterface",
            )

        @JvmStatic
        fun scenarios(): List<EksScenario> = EksScenarios.ALL

        /** Runs [scenario] on a fresh SDK world under [dir] and returns every call its command made. */
        private fun callsOf(
            scenario: EksScenario,
            dir: File,
        ): List<AwsCall> {
            // A workspace exists before any command runs in it; the state file's lock is made inside it.
            check(dir.mkdirs()) { "could not make the workspace $dir" }
            val world = EksRig(dir)
            scenario.arrange(world)
            val outcome = runCatching { world.run(scenario.command) }
            // Only the failed cluster fails `up`; any other failure means the world is wrong, not the policy.
            if (scenario !== EksScenarios.CLUSTER_FAILED) {
                assertThat(outcome.exceptionOrNull()).describedAs(scenario.name).isNull()
            }
            return world.calls.calls
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarios")
    fun `the setup policies allow every call of the scenario`(scenario: EksScenario) {
        val calls = callsOf(scenario, File(dir, "world"))

        assertThat(calls).isNotEmpty()
        assertThat(calls.filterNot(evaluator::allows)).describedAs("calls the policies refuse").isEmpty()
    }

    @Test
    fun `the scenarios together make exactly the expected actions`() {
        val actions =
            EksScenarios.ALL
                .mapIndexed { index, scenario -> callsOf(scenario, File(dir, "world-$index")) }
                .flatten()
                .map { it.action }
                .toSet()

        assertThat(actions).containsExactlyInAnyOrderElementsOf(EXPECTED_ACTIONS)
    }

    @Test
    fun `the cleanup statements allow deleting what EKS made, and only for an edl-eks cluster`() {
        val ours =
            AwsCall("ec2:DeleteSecurityGroup", "arn:aws:ec2:us-west-2:${InMemoryIam.ACCOUNT}:security-group/sg-1", tag(EksRig.CLUSTER))
        val cni =
            AwsCall(
                "ec2:DeleteNetworkInterface",
                "arn:aws:ec2:us-west-2:${InMemoryIam.ACCOUNT}:network-interface/eni-1",
                resourceTags(mapOf("cluster.k8s.amazonaws.com/name" to EksRig.CLUSTER)),
            )
        val other = ours.copy(context = tag("someone-elses-cluster"))

        assertThat(evaluator.allowedBy(ours)).containsExactly("EksCreatedNetworkCleanup")
        assertThat(evaluator.allowedBy(cni)).containsExactly("EksCniNetworkCleanup")
        assertThat(evaluator.allows(other)).isFalse()
    }

    @Test
    fun `the EKS policy refuses an untagged create, a change to what easy-db-lab did not make, and other role policies`() {
        val eks = "arn:aws:eks:us-west-2:${InMemoryIam.ACCOUNT}"
        val role = "arn:aws:iam::${InMemoryIam.ACCOUNT}:role/${EksRig.CLUSTER}-node"
        val foreign =
            listOf(
                AwsCall("eks:CreateCluster", "$eks:cluster/prod", requestTags(mapOf("team" to "data"))),
                AwsCall("eks:CreateNodegroup", "$eks:nodegroup/prod/workers/0a1b", requestTags(mapOf("team" to "data"))),
                AwsCall("eks:DeleteCluster", "$eks:cluster/prod"),
                AwsCall("eks:UpdateClusterConfig", "$eks:cluster/prod"),
                AwsCall("eks:DeleteNodegroup", "$eks:nodegroup/prod/workers/0a1b"),
                AwsCall("eks:CreateAccessEntry", "$eks:cluster/prod"),
                AwsCall("eks:AssociateAccessPolicy", "$eks:access-entry/prod/role/${InMemoryIam.ACCOUNT}/admin/0a1b"),
                AwsCall("iam:AttachRolePolicy", role, mapOf("iam:PolicyARN" to listOf("arn:aws:iam::aws:policy/AdministratorAccess"))),
            )

        assertThat(foreign.filter(eksPolicy::allows)).describedAs("calls the EKS policy allows").isEmpty()
    }

    private fun tag(cluster: String): Map<String, List<String>> = resourceTags(mapOf("aws:eks:cluster-name" to cluster))
}
