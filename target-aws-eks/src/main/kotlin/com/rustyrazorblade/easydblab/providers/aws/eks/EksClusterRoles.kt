package com.rustyrazorblade.easydblab.providers.aws.eks

import com.rustyrazorblade.easydblab.providers.aws.IamPolicyAction
import com.rustyrazorblade.easydblab.providers.aws.IamPolicyDocument
import com.rustyrazorblade.easydblab.providers.aws.IamPolicyDocument.Companion.toJson
import com.rustyrazorblade.easydblab.providers.aws.IamPolicyPrincipal
import com.rustyrazorblade.easydblab.providers.aws.IamPolicyStatement
import com.rustyrazorblade.easydblab.providers.aws.IamRoleAdmin
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.iam.model.CreateRoleRequest
import software.amazon.awssdk.services.iam.model.EntityAlreadyExistsException
import software.amazon.awssdk.services.iam.model.GetRoleRequest
import software.amazon.awssdk.services.iam.model.ListAttachedRolePoliciesRequest
import software.amazon.awssdk.services.iam.model.NoSuchEntityException
import software.amazon.awssdk.services.iam.model.Role
import software.amazon.awssdk.services.iam.model.Tag

/**
 * The IAM roles of an EKS cluster: the role the control plane assumes and the role the nodes
 * assume. A port, so the lifecycle tests run on a fake and the IAM adapter on LocalStack.
 */
interface EksClusterRoles {
    /**
     * Makes the role [spec] names, or keeps the one there, and attaches each of its policies that
     * is not attached; returns the role's ARN.
     */
    fun ensure(spec: EksRoleSpec): String

    /** The IAM path of [roleName], such as `/` or `/aws-reserved/sso.amazonaws.com/`. */
    fun rolePath(roleName: String): String

    /** Whether [roleName] exists. */
    fun exists(roleName: String): Boolean

    /** Deletes [roleName] with everything that holds it; a role that is gone counts as deleted. */
    fun delete(roleName: String)
}

/**
 * One EKS role: its name, the service that assumes it, its AWS managed policies and its tags.
 *
 * @property trustedService the service principal of the trust policy, such as `eks.amazonaws.com`
 */
data class EksRoleSpec(
    val name: String,
    val trustedService: String,
    val policyArns: List<String>,
    val tags: Map<String, String>,
)

/**
 * [EksClusterRoles] on IAM. It makes the role itself, because the EKS trust is not one of the
 * shared trust policies, and leaves the attach and the delete to [IamRoleAdmin].
 */
class IamEksClusterRoles(
    private val iam: IamClient,
    private val admin: IamRoleAdmin,
) : EksClusterRoles {
    override fun ensure(spec: EksRoleSpec): String {
        val role = findRole(spec.name) ?: create(spec)
        val attached =
            iam
                .listAttachedRolePoliciesPaginator(ListAttachedRolePoliciesRequest.builder().roleName(spec.name).build())
                .attachedPolicies()
                .map { it.policyArn() }
                .toSet()
        spec.policyArns
            .filterNot { it in attached }
            .forEach { admin.attachManagedPolicy(spec.name, it) }
        return role.arn()
    }

    override fun rolePath(roleName: String): String = findRole(roleName)?.path() ?: "/"

    override fun exists(roleName: String): Boolean = findRole(roleName) != null

    override fun delete(roleName: String) = admin.deleteRole(roleName)

    private fun findRole(roleName: String): Role? =
        try {
            iam.getRole(GetRoleRequest.builder().roleName(roleName).build()).role()
        } catch (_: NoSuchEntityException) {
            null
        }

    private fun create(spec: EksRoleSpec): Role {
        val request =
            CreateRoleRequest
                .builder()
                .roleName(spec.name)
                .assumeRolePolicyDocument(trustPolicy(spec.trustedService))
                .description("easy-db-lab EKS role")
                .tags(
                    spec.tags.map { (key, value) ->
                        Tag
                            .builder()
                            .key(key)
                            .value(value)
                            .build()
                    },
                ).build()
        return try {
            iam.createRole(request).role()
        } catch (_: EntityAlreadyExistsException) {
            iam.getRole(GetRoleRequest.builder().roleName(spec.name).build()).role()
        }
    }

    private fun trustPolicy(service: String): String =
        IamPolicyDocument(
            statement =
                listOf(
                    IamPolicyStatement(
                        effect = "Allow",
                        principal = IamPolicyPrincipal.service(service),
                        action = IamPolicyAction.single("sts:AssumeRole"),
                    ),
                ),
        ).toJson()
}
