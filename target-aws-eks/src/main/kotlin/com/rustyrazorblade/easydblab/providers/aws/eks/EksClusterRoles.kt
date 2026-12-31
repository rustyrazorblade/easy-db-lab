package com.rustyrazorblade.easydblab.providers.aws.eks

import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import com.rustyrazorblade.easydblab.providers.aws.IamRoleAdmin
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.iam.model.GetRoleRequest
import software.amazon.awssdk.services.iam.model.ListAttachedRolePoliciesRequest
import software.amazon.awssdk.services.iam.model.NoSuchEntityException
import software.amazon.awssdk.services.iam.model.Role

/**
 * One EKS role: its name, the service trust that lets the role be assumed, its AWS managed
 * policies and its tags.
 */
data class EksRoleSpec(
    val name: String,
    val trust: AWSPolicy.Trust,
    val policyArns: List<String>,
    val tags: Map<String, String>,
)

/**
 * The IAM roles of an EKS cluster: the role the control plane assumes and the role the nodes
 * assume. The create, the attach and the delete are [IamRoleAdmin]'s; this adds the lookups an
 * EKS `up` resumes on and `down` checks.
 */
class EksClusterRoles(
    private val iam: IamClient,
    private val admin: IamRoleAdmin,
) {
    private companion object {
        const val DESCRIPTION = "easy-db-lab EKS role"
    }

    /**
     * Makes the role [spec] names, or keeps the one there, and attaches each of its policies that
     * is not attached; returns the role's ARN.
     */
    fun ensure(spec: EksRoleSpec): String {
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

    /** The IAM path of [roleName], such as `/` or `/aws-reserved/sso.amazonaws.com/`. */
    fun rolePath(roleName: String): String = findRole(roleName)?.path() ?: "/"

    /** Whether [roleName] exists. */
    fun exists(roleName: String): Boolean = findRole(roleName) != null

    /** Deletes [roleName] with everything that holds it; a role that is gone counts as deleted. */
    fun delete(roleName: String) = admin.deleteRole(roleName)

    private fun findRole(roleName: String): Role? =
        try {
            iam.getRole(GetRoleRequest.builder().roleName(roleName).build()).role()
        } catch (_: NoSuchEntityException) {
            null
        }

    private fun create(spec: EksRoleSpec): Role {
        admin.createRole(spec.name, spec.trust, DESCRIPTION, spec.tags)
        return findRole(spec.name) ?: error("IAM role ${spec.name} is not there after it was made")
    }
}
