package com.rustyrazorblade.easydblab.providers.aws.eks

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy.Trust
import com.rustyrazorblade.easydblab.providers.aws.IamRoleAdmin
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.iam.model.GetRoleRequest
import software.amazon.awssdk.services.iam.model.ListAttachedRolePoliciesRequest
import software.amazon.awssdk.services.iam.model.ListRoleTagsRequest
import java.net.URLDecoder
import java.util.UUID

/**
 * [EksClusterRoles] against LocalStack IAM, one row per EKS role: `ensure` makes the role with a
 * trust policy that names its service, its tags and its AWS managed policies; a second `ensure` is a
 * no-op that returns the same ARN and attaches nothing twice; `delete` removes the role with its
 * policies attached, which IAM refuses to delete as is, and a second `delete` does nothing.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EksClusterRolesIntegrationTest {
    private lateinit var iam: IamClient
    private lateinit var roles: EksClusterRoles

    @BeforeAll
    fun setupClients() {
        iam = LocalStackClients.iamClient()
        roles = EksClusterRoles(iam, IamRoleAdmin(iam))
    }

    @AfterAll
    fun closeClients() {
        iam.close()
    }

    /** The two EKS roles: each row is a role kind, its trust, the service it trusts, the one it must not trust, and its policies. */
    fun roleKinds(): List<Arguments> =
        listOf(
            Arguments.of("cluster", Trust.EKSService, "eks.amazonaws.com", "ec2.amazonaws.com", EksConstants.CLUSTER_ROLE_POLICIES),
            Arguments.of("node", Trust.EC2Service, "ec2.amazonaws.com", "eks.amazonaws.com", EksConstants.NODE_ROLE_POLICIES),
        )

    private fun trustDocument(roleName: String): String =
        URLDecoder.decode(
            iam.getRole(GetRoleRequest.builder().roleName(roleName).build()).role().assumeRolePolicyDocument(),
            Charsets.UTF_8,
        )

    private fun attachedPolicies(roleName: String): List<String> =
        iam
            .listAttachedRolePolicies(ListAttachedRolePoliciesRequest.builder().roleName(roleName).build())
            .attachedPolicies()
            .map { it.policyArn() }

    private fun roleTags(roleName: String): Map<String, String> =
        iam
            .listRoleTags(ListRoleTagsRequest.builder().roleName(roleName).build())
            .tags()
            .associate { it.key() to it.value() }

    @ParameterizedTest(name = "{0} role")
    @MethodSource("roleKinds")
    fun `ensure makes the role once with its trust, tags and policies, and delete removes it`(
        kind: String,
        trust: Trust,
        trustedService: String,
        untrustedService: String,
        policyArns: List<String>,
    ) {
        val id8 = UUID.randomUUID().toString().take(EksConstants.ID_LENGTH)
        val name = "${EksConstants.ROLE_NAME_PREFIX}$id8-$kind"
        val tags = mapOf("ClusterId" to id8, "Owner" to "owner@example.com", "easy_cass_lab" to "1")
        val spec = EksRoleSpec(name = name, trust = trust, policyArns = policyArns, tags = tags)

        val arn = roles.ensure(spec)

        assertThat(arn).endsWith(":role/$name")
        assertThat(trustDocument(name)).contains(trustedService, "sts:AssumeRole").doesNotContain(untrustedService)
        assertThat(roleTags(name)).containsAllEntriesOf(tags)
        assertThat(attachedPolicies(name)).containsExactlyInAnyOrderElementsOf(policyArns)

        assertThat(roles.ensure(spec)).isEqualTo(arn)
        assertThat(attachedPolicies(name)).containsExactlyInAnyOrderElementsOf(policyArns)
        assertThat(roles.exists(name)).isTrue()

        assertThatCode { roles.delete(name) }.doesNotThrowAnyException()
        assertThat(roles.exists(name)).isFalse()
        assertThatCode { roles.delete(name) }.doesNotThrowAnyException()
    }
}
