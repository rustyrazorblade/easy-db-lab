package com.rustyrazorblade.easydblab.services.aws.eks

import software.amazon.awssdk.core.SdkRequest
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.iam.model.AttachRolePolicyRequest
import software.amazon.awssdk.services.iam.model.AttachRolePolicyResponse
import software.amazon.awssdk.services.iam.model.AttachedPolicy
import software.amazon.awssdk.services.iam.model.CreateRoleRequest
import software.amazon.awssdk.services.iam.model.CreateRoleResponse
import software.amazon.awssdk.services.iam.model.DeleteConflictException
import software.amazon.awssdk.services.iam.model.DeleteRoleRequest
import software.amazon.awssdk.services.iam.model.DeleteRoleResponse
import software.amazon.awssdk.services.iam.model.DetachRolePolicyRequest
import software.amazon.awssdk.services.iam.model.DetachRolePolicyResponse
import software.amazon.awssdk.services.iam.model.EntityAlreadyExistsException
import software.amazon.awssdk.services.iam.model.GetRoleRequest
import software.amazon.awssdk.services.iam.model.GetRoleResponse
import software.amazon.awssdk.services.iam.model.InstanceProfile
import software.amazon.awssdk.services.iam.model.ListAttachedRolePoliciesRequest
import software.amazon.awssdk.services.iam.model.ListAttachedRolePoliciesResponse
import software.amazon.awssdk.services.iam.model.ListInstanceProfilesForRoleRequest
import software.amazon.awssdk.services.iam.model.ListInstanceProfilesForRoleResponse
import software.amazon.awssdk.services.iam.model.ListRolePoliciesRequest
import software.amazon.awssdk.services.iam.model.ListRolePoliciesResponse
import software.amazon.awssdk.services.iam.model.NoSuchEntityException
import software.amazon.awssdk.services.iam.model.RemoveRoleFromInstanceProfileRequest
import software.amazon.awssdk.services.iam.model.RemoveRoleFromInstanceProfileResponse
import software.amazon.awssdk.services.iam.model.Role
import software.amazon.awssdk.services.iam.model.Tag
import java.time.Instant

/**
 * An in-memory IAM holding roles, their attached policies and their instance profiles, behind a
 * real [IamClient] interface. Each call is recorded in [calls] as IAM authorizes it, and in [log]
 * by its action name.
 */
class InMemoryIam(
    private val account: String = ACCOUNT,
    private val calls: AwsCallLog = AwsCallLog(),
    val log: MutableList<String> = mutableListOf(),
) {
    companion object {
        const val ACCOUNT = "111122223333"
    }

    /** One role as IAM holds it. */
    class RoleRecord(
        val name: String,
        val path: String,
        val trust: String,
        val tags: Map<String, String>,
        val attached: MutableSet<String> = mutableSetOf(),
        val instanceProfiles: MutableList<String> = mutableListOf(),
    )

    val roles = mutableMapOf<String, RoleRecord>()

    val client: IamClient = sdkClient(IamClient::class.java, ::answer)

    /** Adds a role [name] at [path], as one an administrator made. */
    fun seedRole(
        name: String,
        path: String,
        tags: Map<String, String> = emptyMap(),
    ) {
        roles[name] = RoleRecord(name, path, "{}", tags)
    }

    private fun roleArn(name: String): String = "arn:aws:iam::$account:role${roles[name]?.path ?: "/"}$name"

    private fun record(
        action: String,
        role: String,
        context: Map<String, List<String>> = emptyMap(),
    ) {
        log += action
        calls.add(AwsCall("iam:$action", roleArn(role), resourceTags(roles[role]?.tags.orEmpty()) + context))
    }

    private fun role(name: String): RoleRecord =
        roles[name] ?: throw NoSuchEntityException.builder().message("The role with name $name cannot be found.").build()

    private fun answer(request: SdkRequest): Any? =
        when (request) {
            is GetRoleRequest -> {
                record("GetRole", request.roleName())
                GetRoleResponse.builder().role(role(request.roleName()).toSdk()).build()
            }
            is CreateRoleRequest -> create(request)
            is ListAttachedRolePoliciesRequest -> {
                record("ListAttachedRolePolicies", request.roleName())
                val attached =
                    role(request.roleName()).attached.map {
                        AttachedPolicy
                            .builder()
                            .policyArn(it)
                            .policyName(it.substringAfterLast('/'))
                            .build()
                    }
                ListAttachedRolePoliciesResponse
                    .builder()
                    .attachedPolicies(attached)
                    .isTruncated(false)
                    .build()
            }
            is AttachRolePolicyRequest -> {
                record("AttachRolePolicy", request.roleName(), mapOf("iam:PolicyARN" to listOf(request.policyArn())))
                role(request.roleName()).attached += request.policyArn()
                AttachRolePolicyResponse.builder().build()
            }
            is DetachRolePolicyRequest -> {
                record("DetachRolePolicy", request.roleName(), mapOf("iam:PolicyARN" to listOf(request.policyArn())))
                role(request.roleName()).attached -= request.policyArn()
                DetachRolePolicyResponse.builder().build()
            }
            else -> removal(request)
        }

    private fun removal(request: SdkRequest): Any? =
        when (request) {
            is ListRolePoliciesRequest -> {
                record("ListRolePolicies", request.roleName())
                role(request.roleName())
                ListRolePoliciesResponse
                    .builder()
                    .policyNames(emptyList())
                    .isTruncated(false)
                    .build()
            }
            is ListInstanceProfilesForRoleRequest -> {
                record("ListInstanceProfilesForRole", request.roleName())
                val profiles = role(request.roleName()).instanceProfiles.map(::instanceProfile)
                ListInstanceProfilesForRoleResponse
                    .builder()
                    .instanceProfiles(profiles)
                    .isTruncated(false)
                    .build()
            }
            is RemoveRoleFromInstanceProfileRequest -> {
                log += "RemoveRoleFromInstanceProfile"
                calls.add(
                    AwsCall("iam:RemoveRoleFromInstanceProfile", "arn:aws:iam::$account:instance-profile/${request.instanceProfileName()}"),
                )
                role(request.roleName()).instanceProfiles -= request.instanceProfileName()
                RemoveRoleFromInstanceProfileResponse.builder().build()
            }
            is DeleteRoleRequest -> {
                record("DeleteRole", request.roleName())
                val role = role(request.roleName())
                if (role.attached.isNotEmpty() || role.instanceProfiles.isNotEmpty()) {
                    throw DeleteConflictException.builder().message("Cannot delete entity, must detach all policies first.").build()
                }
                roles -= role.name
                DeleteRoleResponse.builder().build()
            }
            else -> null
        }

    private fun create(request: CreateRoleRequest): CreateRoleResponse {
        val name = request.roleName()
        val tags = request.tags().associate { it.key() to it.value() }
        val tagContext = requestTags(tags) + mapOf("aws:TagKeys" to tags.keys.toList())
        log += "CreateRole"
        calls.add(AwsCall("iam:CreateRole", "arn:aws:iam::$account:role/$name", tagContext))
        if (tags.isNotEmpty()) calls.add(AwsCall("iam:TagRole", "arn:aws:iam::$account:role/$name", tagContext))
        if (name in roles) throw EntityAlreadyExistsException.builder().message("Role with name $name already exists.").build()
        val role = RoleRecord(name, request.path() ?: "/", request.assumeRolePolicyDocument(), tags)
        roles[name] = role
        return CreateRoleResponse.builder().role(role.toSdk()).build()
    }

    private fun instanceProfile(name: String): InstanceProfile =
        InstanceProfile
            .builder()
            .instanceProfileName(name)
            .arn("arn:aws:iam::$account:instance-profile/$name")
            .path("/")
            .instanceProfileId("AIPA$name")
            .createDate(Instant.EPOCH)
            .build()

    private fun RoleRecord.toSdk(): Role =
        Role
            .builder()
            .roleName(name)
            .path(path)
            .arn(roleArn(name))
            .roleId("AROA$name")
            .createDate(Instant.EPOCH)
            .assumeRolePolicyDocument(trust)
            .tags(
                tags.map {
                    Tag
                        .builder()
                        .key(it.key)
                        .value(it.value)
                        .build()
                },
            ).build()
}
