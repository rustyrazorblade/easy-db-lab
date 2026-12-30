package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.iam.model.AddRoleToInstanceProfileRequest
import software.amazon.awssdk.services.iam.model.CreateInstanceProfileRequest
import software.amazon.awssdk.services.iam.model.CreatePolicyRequest
import software.amazon.awssdk.services.iam.model.GetRoleRequest
import software.amazon.awssdk.services.iam.model.ListAttachedRolePoliciesRequest
import software.amazon.awssdk.services.iam.model.ListInstanceProfilesForRoleRequest
import software.amazon.awssdk.services.iam.model.ListRoleTagsRequest
import software.amazon.awssdk.services.iam.model.NoSuchEntityException
import software.amazon.awssdk.services.iam.model.PutRolePolicyRequest
import java.util.UUID

/**
 * [IamRoleAdmin] against LocalStack IAM: a role is created with its trust policy and tags and
 * takes managed policies, and [IamRoleAdmin.deleteRole] removes a role that holds managed and
 * inline policies and sits in an instance profile, which IAM refuses to delete as is.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IamRoleAdminIntegrationTest {
    private lateinit var iamClient: IamClient
    private lateinit var roleAdmin: IamRoleAdmin

    private val s3ReadOnly =
        """{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Action":"s3:GetObject","Resource":"*"}]}"""

    @BeforeAll
    fun setupClients() {
        iamClient = LocalStackClients.iamClient()
        roleAdmin = IamRoleAdmin(iamClient)
    }

    private fun unique(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"

    private fun customerPolicy(): String =
        iamClient
            .createPolicy(
                CreatePolicyRequest
                    .builder()
                    .policyName(unique("ira-policy"))
                    .policyDocument(s3ReadOnly)
                    .build(),
            ).policy()
            .arn()

    @Test
    fun `createRole twice keeps one role with its tags, and attachManagedPolicy attaches`() {
        val roleName = unique("ira-create")
        val policyArn = customerPolicy()

        roleAdmin.createRole(roleName, AWSPolicy.Trust.EC2Service, "test role", mapOf("team" to "db"))
        roleAdmin.createRole(roleName, AWSPolicy.Trust.EC2Service, "test role", mapOf("team" to "db"))
        roleAdmin.attachManagedPolicy(roleName, policyArn)

        val tags = iamClient.listRoleTags(ListRoleTagsRequest.builder().roleName(roleName).build()).tags()
        val attached =
            iamClient.listAttachedRolePolicies(ListAttachedRolePoliciesRequest.builder().roleName(roleName).build()).attachedPolicies()
        assertThat(tags.associate { it.key() to it.value() }).containsEntry("team", "db")
        assertThat(attached.map { it.policyArn() }).containsExactly(policyArn)
    }

    @Test
    fun `deleteRole removes a role with policies and an instance profile, and a second delete is a no-op`() {
        val roleName = unique("ira-delete")
        val profileName = unique("ira-profile")
        roleAdmin.createRole(roleName, AWSPolicy.Trust.EC2Service, "test role", mapOf("team" to "db"))
        roleAdmin.attachManagedPolicy(roleName, customerPolicy())
        roleAdmin.attachManagedPolicy(roleName, customerPolicy())
        iamClient.putRolePolicy(
            PutRolePolicyRequest
                .builder()
                .roleName(roleName)
                .policyName("inline")
                .policyDocument(s3ReadOnly)
                .build(),
        )
        iamClient.createInstanceProfile(CreateInstanceProfileRequest.builder().instanceProfileName(profileName).build())
        iamClient.addRoleToInstanceProfile(
            AddRoleToInstanceProfileRequest
                .builder()
                .instanceProfileName(profileName)
                .roleName(roleName)
                .build(),
        )
        assertThat(
            iamClient
                .listInstanceProfilesForRole(ListInstanceProfilesForRoleRequest.builder().roleName(roleName).build())
                .instanceProfiles(),
        ).hasSize(1)

        roleAdmin.deleteRole(roleName)
        roleAdmin.deleteRole(roleName)

        assertThatThrownBy { iamClient.getRole(GetRoleRequest.builder().roleName(roleName).build()) }
            .isInstanceOf(NoSuchEntityException::class.java)
    }
}
