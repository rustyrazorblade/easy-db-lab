package com.rustyrazorblade.easydblab.providers.aws

import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.iam.model.AttachRolePolicyRequest
import software.amazon.awssdk.services.iam.model.CreateRoleRequest
import software.amazon.awssdk.services.iam.model.DeleteRolePolicyRequest
import software.amazon.awssdk.services.iam.model.DeleteRoleRequest
import software.amazon.awssdk.services.iam.model.DetachRolePolicyRequest
import software.amazon.awssdk.services.iam.model.EntityAlreadyExistsException
import software.amazon.awssdk.services.iam.model.IamException
import software.amazon.awssdk.services.iam.model.ListAttachedRolePoliciesRequest
import software.amazon.awssdk.services.iam.model.ListInstanceProfilesForRoleRequest
import software.amazon.awssdk.services.iam.model.ListRolePoliciesRequest
import software.amazon.awssdk.services.iam.model.NoSuchEntityException
import software.amazon.awssdk.services.iam.model.RemoveRoleFromInstanceProfileRequest
import software.amazon.awssdk.services.iam.model.Tag

/**
 * The IAM role primitives every AWS target needs: create a role, attach a managed policy, and
 * delete a role with everything that holds it.
 *
 * Each call is idempotent: a role that exists counts as created, and a role that is gone counts
 * as deleted, so a re-run after a partial failure finishes the job.
 */
class IamRoleAdmin(
    private val iamClient: IamClient,
) {
    private companion object {
        private val log = KotlinLogging.logger {}
    }

    /** Creates [roleName] with the [trust] policy; a role of that name that exists already is kept as is. */
    fun createRole(
        roleName: String,
        trust: AWSPolicy.Trust,
        description: String,
        tags: Map<String, String> = emptyMap(),
    ) {
        try {
            val request =
                CreateRoleRequest
                    .builder()
                    .roleName(roleName)
                    .assumeRolePolicyDocument(trust.toJson())
                    .description(description)
                    .apply {
                        if (tags.isNotEmpty()) {
                            tags(
                                tags.map { (k, v) ->
                                    Tag
                                        .builder()
                                        .key(k)
                                        .value(v)
                                        .build()
                                },
                            )
                        }
                    }.build()

            iamClient.createRole(request)
            log.info { "Created IAM role: $roleName" }
        } catch (e: EntityAlreadyExistsException) {
            log.info { "IAM role already exists: $roleName" }
        } catch (e: IamException) {
            log.error(e) { "Failed to create IAM role: $roleName - ${e.message}" }
            throw e
        }
    }

    /** Attaches the managed policy [policyArn] to [roleName], retrying while IAM has not yet seen a new role. */
    fun attachManagedPolicy(
        roleName: String,
        policyArn: String,
    ) {
        val retry = Retry.of("attach-policy-$roleName", RetryUtil.createIAMRetryConfig())

        Retry
            .decorateRunnable(retry) {
                val request =
                    AttachRolePolicyRequest
                        .builder()
                        .roleName(roleName)
                        .policyArn(policyArn)
                        .build()
                iamClient.attachRolePolicy(request)
            }.run()
    }

    /**
     * Deletes [roleName]: detaches every managed policy, deletes every inline policy, removes the
     * role from each instance profile that holds it, then deletes the role. IAM refuses to delete
     * a role while any of those remain. A role that does not exist counts as deleted.
     */
    fun deleteRole(roleName: String) {
        try {
            iamClient
                .listAttachedRolePoliciesPaginator(ListAttachedRolePoliciesRequest.builder().roleName(roleName).build())
                .attachedPolicies()
                .forEach { policy ->
                    iamClient.detachRolePolicy(
                        DetachRolePolicyRequest
                            .builder()
                            .roleName(roleName)
                            .policyArn(policy.policyArn())
                            .build(),
                    )
                }
            iamClient
                .listRolePoliciesPaginator(ListRolePoliciesRequest.builder().roleName(roleName).build())
                .policyNames()
                .forEach { name ->
                    iamClient.deleteRolePolicy(
                        DeleteRolePolicyRequest
                            .builder()
                            .roleName(roleName)
                            .policyName(name)
                            .build(),
                    )
                }
            iamClient
                .listInstanceProfilesForRolePaginator(ListInstanceProfilesForRoleRequest.builder().roleName(roleName).build())
                .instanceProfiles()
                .forEach { profile ->
                    iamClient.removeRoleFromInstanceProfile(
                        RemoveRoleFromInstanceProfileRequest
                            .builder()
                            .instanceProfileName(profile.instanceProfileName())
                            .roleName(roleName)
                            .build(),
                    )
                }
            iamClient.deleteRole(DeleteRoleRequest.builder().roleName(roleName).build())
            log.info { "Deleted IAM role: $roleName" }
        } catch (e: NoSuchEntityException) {
            log.info { "IAM role already gone: $roleName" }
        }
    }
}
