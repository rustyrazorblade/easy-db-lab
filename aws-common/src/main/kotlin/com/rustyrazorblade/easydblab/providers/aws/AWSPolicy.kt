package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.Policy
import com.rustyrazorblade.easydblab.providers.aws.IamPolicyDocument.Companion.toJson
import org.apache.commons.text.StringSubstitutor

/**
 * Centralized AWS policy definitions for easy-db-lab.
 * Provides type-safe access to all AWS policies used throughout the application.
 *
 * ## Policy Categories
 * - **Trust Policies**: Define which AWS services can assume IAM roles
 * - **User IAM Policies**: Policies users need to create easy-db-lab resources
 * - **Inline Policies**: Runtime-generated policies attached to IAM roles
 * - **Managed Policies**: References to AWS-managed policy ARNs
 *
 * ## Usage Examples
 * ```kotlin
 * // Trust policy for EC2 service
 * val trustPolicy = AWSPolicy.Trust.EC2Service.toJson()
 *
 * // Inline S3 access policy
 * val s3Policy = AWSPolicy.Inline.S3Access("my-bucket").toJson()
 *
 * // AWS managed policy ARN
 * val managedArn = AWSPolicy.Managed.EMRServiceRole.arn
 *
 * // User IAM policies with account ID substitution
 * val userPolicies = AWSPolicy.UserIAM.loadAll("123456789012")
 * ```
 */
sealed class AWSPolicy {
    /**
     * Generates the JSON representation of this policy.
     * @return Policy document as JSON string
     * @throws UnsupportedOperationException for managed policies (use ARN instead)
     */
    abstract fun toJson(): String

    /**
     * Trust policies (assume role policies) that define which AWS services can assume IAM roles.
     * These policies are static and don't require variable substitution.
     */
    sealed class Trust : AWSPolicy() {
        /**
         * Trust policy allowing EC2 service to assume the role.
         * Used by: EasyDBLabEC2Role, EasyDBLabEMREC2Role
         */
        data object EC2Service : Trust() {
            override fun toJson() =
                IamPolicyDocument(
                    statement =
                        listOf(
                            IamPolicyStatement(
                                effect = "Allow",
                                principal = IamPolicyPrincipal.service("ec2.amazonaws.com"),
                                action = IamPolicyAction.single("sts:AssumeRole"),
                            ),
                        ),
                ).toJson()
        }

        /**
         * Trust policy allowing EMR service to assume the role.
         * Used by: EasyDBLabEMRServiceRole
         */
        data object EMRService : Trust() {
            override fun toJson() =
                IamPolicyDocument(
                    statement =
                        listOf(
                            IamPolicyStatement(
                                effect = "Allow",
                                principal = IamPolicyPrincipal.service("elasticmapreduce.amazonaws.com"),
                                action = IamPolicyAction.single("sts:AssumeRole"),
                            ),
                        ),
                ).toJson()
        }

        /**
         * Trust policy allowing the EKS control plane to assume the role.
         * Used by: the EKS target's cluster role
         */
        data object EKSService : Trust() {
            override fun toJson() =
                IamPolicyDocument(
                    statement =
                        listOf(
                            IamPolicyStatement(
                                effect = "Allow",
                                principal = IamPolicyPrincipal.service("eks.amazonaws.com"),
                                action = IamPolicyAction.single("sts:AssumeRole"),
                            ),
                        ),
                ).toJson()
        }
    }

    /**
     * User IAM policies that users must attach to their AWS account to use easy-db-lab.
     * These policies are loaded from JSON resource files with account ID substitution.
     *
     * The catalog holds five policies. The VM (EC2) target needs the first four ([VM_SETUP_NAMES]);
     * the EKS target needs [EKS_SETUP_NAMES]:
     * 1. EasyDBLabEC2 - EC2 operations and PassRole
     * 2. EasyDBLabIAM - IAM and S3 management
     * 3. EasyDBLabEMR - EMR cluster operations
     * 4. EasyDBLabOpenSearch - OpenSearch domain operations
     * 5. EasyDBLabEKS - EKS clusters and node groups, their `edl-eks-*` roles, and the network EKS leaves
     */
    sealed class UserIAM : AWSPolicy() {
        override fun toJson(): String =
            throw UnsupportedOperationException("Use loadAll() to get user policies with account ID substitution")

        companion object {
            const val EC2_POLICY = "EasyDBLabEC2"
            const val IAM_POLICY = "EasyDBLabIAM"
            const val EMR_POLICY = "EasyDBLabEMR"
            const val OPENSEARCH_POLICY = "EasyDBLabOpenSearch"
            const val EKS_POLICY = "EasyDBLabEKS"

            /** Every lab user policy name, in the order [loadAll] returns them. */
            val ALL_NAMES = listOf(EC2_POLICY, IAM_POLICY, EMR_POLICY, OPENSEARCH_POLICY, EKS_POLICY)

            /** The policies the VM (EC2) target needs: instances and VPCs, IAM and S3, EMR and OpenSearch. */
            val VM_SETUP_NAMES = listOf(EC2_POLICY, IAM_POLICY, EMR_POLICY, OPENSEARCH_POLICY)

            /** The policies an EKS profile's setup offers to print: the VPC and bucket work, and EKS itself. */
            val EKS_SETUP_NAMES = listOf(EC2_POLICY, IAM_POLICY, EKS_POLICY)

            /** Each policy's resource file, by name. */
            private val FILES =
                mapOf(
                    EC2_POLICY to "iam-policy-ec2.json",
                    IAM_POLICY to "iam-policy-iam-s3.json",
                    EMR_POLICY to "iam-policy-emr.json",
                    OPENSEARCH_POLICY to "iam-policy-opensearch.json",
                    EKS_POLICY to "iam-policy-eks.json",
                )

            /**
             * Loads every user IAM policy from its JSON resource file, filling the
             * `__ACCOUNT_ID__`, `__LEGACY_TAG_KEY__` and `__TAG_VALUE__` placeholders with the
             * `__KEY__` substitution `TemplateService` uses. It does the substitution itself because
             * `TemplateService` builds its variables from the loaded cluster state and the profile
             * destination, while this runs on setup paths with no cluster state and fills only
             * three fixed keys.
             *
             * @param accountId The AWS account ID put in place of `__ACCOUNT_ID__`. Setup paths with
             *   no working credentials pass [AwsConstants.AWS.ACCOUNT_ID_PLACEHOLDER], so the policies
             *   they show read `ACCOUNT_ID` where the account goes.
             * @return List of Policy objects with name and processed JSON content
             * @throws IllegalStateException if unable to load policy template files
             */
            fun loadAll(accountId: String): List<Policy> = load(accountId, ALL_NAMES)

            /** The policies [names], in that order, filled as [loadAll] fills them. */
            fun load(
                accountId: String,
                names: List<String>,
            ): List<Policy> =
                names.map { policyName ->
                    val fileName = FILES[policyName] ?: error("Unknown IAM policy: $policyName")
                    val policyStream =
                        Policy::class.java.getResourceAsStream("/com/rustyrazorblade/easydblab/$fileName")
                    val policyContent =
                        policyStream?.bufferedReader()?.use { it.readText() }
                            ?: error("Unable to load IAM policy template: $fileName")

                    val processedContent =
                        StringSubstitutor(
                            mapOf(
                                "ACCOUNT_ID" to accountId,
                                "LEGACY_TAG_KEY" to Constants.Vpc.LEGACY_TAG_KEY,
                                "TAG_VALUE" to Constants.Vpc.TAG_VALUE,
                            ),
                            "__",
                            "__",
                        ).replace(policyContent)

                    Policy(name = policyName, body = processedContent)
                }
        }
    }

    /**
     * Inline policies generated at runtime with variable substitution.
     * These policies are attached directly to IAM roles and require dynamic values.
     */
    sealed class Inline : AWSPolicy() {
        /**
         * S3 access policy granting full S3 access to all easy-db-lab buckets.
         * Uses wildcard pattern to support per-environment buckets.
         * Attached to IAM roles to allow EC2 instances to access cluster data.
         * Also includes s3:ListAllMyBuckets for S3Manager web UI, and denies deleting observability
         * data (metrics, logs, traces, annotations). `up` re-applies it every time.
         */
        data class S3AccessWildcard(
            val accountId: String,
        ) : Inline() {
            override fun toJson() =
                IamPolicyDocument(
                    statement =
                        listOf(
                            IamPolicyStatement(
                                effect = "Allow",
                                action = IamPolicyAction.single("s3:ListAllMyBuckets"),
                                resource = IamPolicyResource.single("*"),
                            ),
                            IamPolicyStatement(
                                effect = "Allow",
                                action = IamPolicyAction.single("s3:*"),
                                resource =
                                    IamPolicyResource.multiple(
                                        listOf(
                                            "arn:aws:s3:::easy-db-lab-*",
                                            "arn:aws:s3:::easy-db-lab-*/*",
                                        ),
                                    ),
                            ),
                            IamPolicyStatement(
                                effect = "Allow",
                                action =
                                    IamPolicyAction.multiple(
                                        listOf(
                                            "cloudwatch:*",
                                            "logs:*",
                                            "ec2:*",
                                            "iam:ListAccountAliases",
                                            "tag:GetResources",
                                            "oam:ListSinks",
                                            "oam:ListAttachedLinks",
                                            "ecr:GetAuthorizationToken",
                                        ),
                                    ),
                                resource = IamPolicyResource.single("*"),
                            ),
                            IamPolicyStatement(
                                effect = "Allow",
                                action =
                                    IamPolicyAction.multiple(
                                        listOf(
                                            "ecr:BatchCheckLayerAvailability",
                                            "ecr:GetDownloadUrlForLayer",
                                            "ecr:BatchGetImage",
                                        ),
                                    ),
                                resource = IamPolicyResource.single("arn:aws:ecr:*:$accountId:repository/*"),
                            ),
                            denyDataDeletes(),
                        ),
                ).toJson()

            /**
             * No code path on a cluster may delete dashboards or test documents. An explicit deny
             * beats the s3:* above; the owner's own deletes from a workstation are not affected, so
             * `report upload` still replaces a document. The compacted roots and pyroscope/ are
             * left out: the lease-holding account compactor runs on the cluster with this role, and
             * it and Pyroscope v2 compaction write a merged copy and then remove the sources they
             * merged. Compaction is not deletion. The cluster's own backends have no deletion path.
             */
            private fun denyDataDeletes() =
                IamPolicyStatement(
                    effect = "Deny",
                    action = IamPolicyAction.multiple(listOf("s3:DeleteObject", "s3:DeleteObjectVersion")),
                    resource =
                        IamPolicyResource.multiple(
                            listOf(
                                "${Constants.Observability.GRAFANA_ROOT}/*",
                                "${Constants.Observability.REPORTS_ROOT}/*",
                            ).map { "arn:aws:s3:::easy-db-lab-*/$it" },
                        ),
                )
        }

        /**
         * What the SSM agent on an instance needs to register with Systems Manager and serve
         * Session Manager sessions, and nothing more: AWS's documented minimal Session Manager
         * instance policy, without the KMS statement, since sessions are not KMS-encrypted. It
         * replaces the managed `AmazonSSMManagedInstanceCore`, which also grants Parameter Store
         * reads on every parameter in the account. `ec2messages:*` is left out because SSM Agent
         * 3.3.40.0 and later uses `ssmmessages:*` instead.
         *
         * Every cluster and AMI-builder instance carries it, whichever SSH transport the operator's
         * profile selects, so any node can be reached over Session Manager.
         */
        data object SessionManagerInstance : Inline() {
            override fun toJson() =
                IamPolicyDocument(
                    statement =
                        listOf(
                            IamPolicyStatement(
                                effect = "Allow",
                                action =
                                    IamPolicyAction.multiple(
                                        listOf(
                                            "ssm:UpdateInstanceInformation",
                                            "ssmmessages:CreateControlChannel",
                                            "ssmmessages:CreateDataChannel",
                                            "ssmmessages:OpenControlChannel",
                                            "ssmmessages:OpenDataChannel",
                                        ),
                                    ),
                                resource = IamPolicyResource.single("*"),
                            ),
                        ),
                ).toJson()
        }

        /**
         * S3 bucket policy granting access to all three easy-db-lab IAM roles.
         * Applied to the S3 bucket to allow all roles (EC2, EMR Service, EMR EC2) to access it.
         * It denies the EMR roles every delete under the roots the account compactor compacts. The
         * instance role is not denied: the account compactor runs with it. The deny names the
         * principals rather than "everyone but the compactor", so the owner's own deletes from a
         * workstation still work.
         *
         * @param accountId The AWS account ID for constructing role ARNs
         * @param bucketName The S3 bucket name to apply the policy to
         */
        data class S3BucketPolicy(
            val accountId: String,
            val bucketName: String,
        ) : Inline() {
            override fun toJson() =
                IamPolicyDocument(
                    statement =
                        listOf(
                            IamPolicyStatement(
                                effect = "Allow",
                                principal = IamPolicyPrincipal.aws(clusterRoles()),
                                action = IamPolicyAction.single("s3:*"),
                                resource =
                                    IamPolicyResource.multiple(
                                        listOf(
                                            "arn:aws:s3:::$bucketName",
                                            "arn:aws:s3:::$bucketName/*",
                                        ),
                                    ),
                            ),
                            IamPolicyStatement(
                                effect = "Deny",
                                principal = IamPolicyPrincipal.aws(emrRoles()),
                                action = IamPolicyAction.multiple(listOf("s3:DeleteObject", "s3:DeleteObjectVersion")),
                                resource = IamPolicyResource.multiple(COMPACTED_ROOTS.map { "arn:aws:s3:::$bucketName/$it/*" }),
                            ),
                        ),
                ).toJson()

            private fun clusterRoles() = listOf(roleArn(AwsConstants.AWS.Roles.EC2_INSTANCE_ROLE)) + emrRoles()

            private fun emrRoles() = listOf(AwsConstants.AWS.Roles.EMR_SERVICE_ROLE, AwsConstants.AWS.Roles.EMR_EC2_ROLE).map(::roleArn)

            private fun roleArn(role: String) = "arn:aws:iam::$accountId:role/$role"
        }

        companion object {
            /** The observability roots the account compactor compacts; the EMR roles may not delete under them. */
            val COMPACTED_ROOTS =
                listOf(
                    Constants.Observability.METRICS_ROOT,
                    Constants.Observability.LOGS_ROOT,
                    Constants.Observability.TRACES_ROOT,
                )
        }
    }

    /**
     * AWS managed policy ARNs (not JSON documents, just references).
     * These are pre-existing AWS policies that can be attached to IAM roles.
     */
    sealed class Managed(
        val arn: String,
    ) : AWSPolicy() {
        /**
         * AWS managed policy for EMR service role.
         * Provides permissions necessary for EMR service to create and manage clusters.
         */
        data object EMRServiceRole :
            Managed("arn:aws:iam::aws:policy/service-role/AmazonElasticMapReduceRole")

        /**
         * AWS managed policy for EMR EC2 instances.
         * Provides permissions necessary for EC2 instances in EMR clusters (Spark workers).
         */
        data object EMRForEC2 :
            Managed("arn:aws:iam::aws:policy/service-role/AmazonElasticMapReduceforEC2Role")

        override fun toJson(): String =
            throw UnsupportedOperationException(
                "Managed policies don't have JSON content. Use the 'arn' property instead.",
            )
    }
}
