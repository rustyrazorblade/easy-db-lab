package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.services.ObjectStore
import com.rustyrazorblade.easydblab.services.SparkService
import com.rustyrazorblade.easydblab.services.aws.BucketRegion
import com.rustyrazorblade.easydblab.services.aws.EMRSparkService
import com.rustyrazorblade.easydblab.services.aws.S3ObjectStore
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.InOrder
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.CreateKeyPairRequest
import software.amazon.awssdk.services.ec2.model.CreateKeyPairResponse
import software.amazon.awssdk.services.ec2.model.CreateTagsRequest
import software.amazon.awssdk.services.ec2.model.DescribeKeyPairsRequest
import software.amazon.awssdk.services.ec2.model.DescribeKeyPairsResponse
import software.amazon.awssdk.services.ec2.model.Ec2Exception
import software.amazon.awssdk.services.ec2.model.KeyPairInfo
import software.amazon.awssdk.services.emr.EmrClient
import software.amazon.awssdk.services.emr.model.DescribeStepRequest
import software.amazon.awssdk.services.emr.model.DescribeStepResponse
import software.amazon.awssdk.services.emr.model.Step
import software.amazon.awssdk.services.emr.model.StepState
import software.amazon.awssdk.services.emr.model.StepStatus
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.iam.model.IamException
import software.amazon.awssdk.services.iam.model.PutRolePolicyRequest
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.GetBucketLocationRequest
import software.amazon.awssdk.services.s3.model.GetBucketLocationResponse
import software.amazon.awssdk.services.s3.model.GetBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.GetBucketTaggingResponse
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.PutBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.nio.file.Path
import java.time.Duration
import software.amazon.awssdk.services.ec2.model.Tag as Ec2Tag
import software.amazon.awssdk.services.s3.model.Tag as S3Tag

/**
 * Stubs and readers over mocked AWS SDK clients, for the root module's tests. The AWS SDK is not on
 * root's test compile classpath, so nothing here takes or returns an SDK type: a stub finds its client
 * in Koin (the mocked one [AwsTestModules.awsModule] binds) or keeps it private, and each call stubs an
 * answer, builds a real SDK failure, or reads back what the code under test sent, in project or plain
 * Kotlin types.
 *
 * They exist until the code those tests drive moves into this module with its tests (#1058 lists
 * which, and when).
 */
object AwsSdkStubs {
    private const val HTTP_BAD_REQUEST = 400
    private const val HTTP_FORBIDDEN = 403

    /** S3's answer refusing a request, with [message] and HTTP 403. */
    fun s3Refusal(message: String): RuntimeException =
        S3Exception
            .builder()
            .message(message)
            .statusCode(HTTP_FORBIDDEN)
            .build()

    /** S3's answer with the error code [errorCode], for example `ExpiredToken`, and HTTP 400. */
    fun s3Error(errorCode: String): RuntimeException =
        S3Exception
            .builder()
            .statusCode(HTTP_BAD_REQUEST)
            .awsErrorDetails(AwsErrorDetails.builder().errorCode(errorCode).build())
            .build()

    /** EC2's answer refusing a request, with [message]. */
    fun ec2Failure(message: String): RuntimeException = Ec2Exception.builder().message(message).build()

    /** A failure on the client side, before the service answered: a broken connection, for example. */
    fun clientFailure(message: String): RuntimeException = SdkClientException.create(message)

    /** Mocked EC2 clients: key pair answers and the `CreateTags` requests sent. */
    object Ec2 {
        /** The tags one EC2 `CreateTags` request put on [resources]. */
        data class ResourceTagging(
            val resources: List<String>,
            val tags: Map<String, String>,
        )

        /**
         * A mocked EC2 client that finds one key pair, [keyName] with id [keyPairId] carrying [tags], and
         * creates a new one with [keyMaterial]. [servedBy] makes a mocked [AWSClientFactory] hand it out.
         */
        class KeyPairs(
            keyName: String,
            keyPairId: String,
            tags: Map<String, String>,
            keyMaterial: String,
        ) {
            private val ec2: Ec2Client = mock()

            init {
                val keyPair =
                    KeyPairInfo
                        .builder()
                        .keyName(keyName)
                        .keyPairId(keyPairId)
                        .tags(
                            tags.map { (key, value) ->
                                Ec2Tag
                                    .builder()
                                    .key(key)
                                    .value(value)
                                    .build()
                            },
                        ).build()
                whenever(ec2.describeKeyPairs(any<DescribeKeyPairsRequest>()))
                    .thenReturn(DescribeKeyPairsResponse.builder().keyPairs(keyPair).build())
                whenever(ec2.createKeyPair(any<CreateKeyPairRequest>()))
                    .thenReturn(CreateKeyPairResponse.builder().keyMaterial(keyMaterial).build())
            }

            /** Makes the mocked [factory] hand out this client for both kinds of credentials. */
            fun servedBy(factory: AWSClientFactory) {
                whenever(factory.createEc2Client(any(), any(), any())).thenReturn(ec2)
                whenever(factory.createEc2ClientWithProfile(any(), any())).thenReturn(ec2)
            }

            /** Makes every key pair lookup fail with EC2's [errorCode], at HTTP 400. */
            fun failLookup(errorCode: String) {
                whenever(ec2.describeKeyPairs(any<DescribeKeyPairsRequest>())).thenThrow(
                    Ec2Exception
                        .builder()
                        .statusCode(HTTP_BAD_REQUEST)
                        .awsErrorDetails(AwsErrorDetails.builder().errorCode(errorCode).build())
                        .build(),
                )
            }

            /** Every `CreateTags` request sent to this client, in order. */
            fun resourceTaggings(): List<ResourceTagging> {
                val requests = argumentCaptor<CreateTagsRequest>()
                verify(ec2, atLeast(0)).createTags(requests.capture())
                return requests.allValues.map { request ->
                    ResourceTagging(request.resources(), request.tags().associate { it.key() to it.value() })
                }
            }
        }
    }

    /** The mocked S3 client bound in Koin: bucket tag answers and the bucket requests sent. */
    object S3 {
        /** The tags one tagging request put on [bucket]. */
        data class BucketTagging(
            val bucket: String,
            val tags: Map<String, String>,
        )

        /** The S3 client bound in [koin]: the mocked one from [AwsTestModules.awsModule]. */
        private fun bound(koin: Koin): S3Client = koin.get()

        /** Makes the S3 client bound in [koin] answer every bucket tag read with [tags]. */
        fun bucketTags(
            koin: Koin,
            tags: Map<String, String>,
        ) {
            whenever(bound(koin).getBucketTagging(any<GetBucketTaggingRequest>())).thenReturn(
                GetBucketTaggingResponse
                    .builder()
                    .tagSet(
                        tags.map { (key, value) ->
                            S3Tag
                                .builder()
                                .key(key)
                                .value(value)
                                .build()
                        },
                    ).build(),
            )
        }

        /** Makes every bucket tag read on the S3 client bound in [koin] throw [error]. */
        fun failBucketTagging(
            koin: Koin,
            error: Throwable,
        ) {
            whenever(bound(koin).getBucketTagging(any<GetBucketTaggingRequest>())).thenThrow(error)
        }

        /**
         * Makes every `HeadBucket` request to the S3 client bound in [koin] fail as S3 answers for a
         * bucket in another account: HTTP 403.
         */
        fun refuseHeadBucket(koin: Koin) {
            whenever(bound(koin).headBucket(any<HeadBucketRequest>())).thenThrow(s3Refusal("Forbidden"))
        }

        /** Runs [observe] each time the S3 client bound in [koin] receives a `HeadBucket` request, and answers it as success. */
        fun observeHeadBucket(
            koin: Koin,
            observe: () -> Unit,
        ) {
            // Resolve the client first: building it stubs its own methods, which cannot happen inside this stubbing.
            val s3 = bound(koin)
            doAnswer {
                observe()
                null
            }.whenever(s3).headBucket(any<HeadBucketRequest>())
        }

        /** The bucket of each `HeadBucket` request sent to the S3 client bound in [koin], in order. */
        fun headBuckets(koin: Koin): List<String> {
            val requests = argumentCaptor<HeadBucketRequest>()
            verify(bound(koin), atLeast(0)).headBucket(requests.capture())
            return requests.allValues.map { it.bucket() }
        }

        /** The name of each bucket a `CreateBucket` request to the S3 client bound in [koin] asked for, in order. */
        fun createdBuckets(koin: Koin): List<String> {
            val requests = argumentCaptor<CreateBucketRequest>()
            verify(bound(koin), atLeast(0)).createBucket(requests.capture())
            return requests.allValues.map { it.bucket() }
        }

        /** The bucket of each `PutBucketPolicy` request sent to the S3 client bound in [koin], in order. */
        fun bucketPolicyPuts(koin: Koin): List<String> {
            val requests = argumentCaptor<PutBucketPolicyRequest>()
            verify(bound(koin), atLeast(0)).putBucketPolicy(requests.capture())
            return requests.allValues.map { it.bucket() }
        }

        /** Every `PutBucketTagging` request sent to the S3 client bound in [koin], in order. */
        fun bucketTaggings(koin: Koin): List<BucketTagging> {
            val requests = argumentCaptor<PutBucketTaggingRequest>()
            verify(bound(koin), atLeast(0)).putBucketTagging(requests.capture())
            return requests.allValues.map { request ->
                BucketTagging(request.bucket(), request.tagging().tagSet().associate { it.key() to it.value() })
            }
        }

        /** The real S3 [ObjectStore] over the S3 client bound in [koin]. */
        fun objectStore(koin: Koin): ObjectStore = S3ObjectStore(bound(koin))

        /** A real [BucketRegion] over an S3 client that places every bucket in [region]. */
        fun bucketRegion(region: String): BucketRegion =
            BucketRegion(
                mock<S3Client>().also {
                    whenever(it.getBucketLocation(any<GetBucketLocationRequest>()))
                        .thenReturn(GetBucketLocationResponse.builder().locationConstraint(region).build())
                },
            )
    }

    /** The mocked IAM client bound in Koin: the `PutRolePolicy` requests sent, and their refusal. */
    object Iam {
        /** The IAM client bound in [koin]: the mocked one from [AwsTestModules.awsModule]. */
        private fun bound(koin: Koin): IamClient = koin.get()

        /** The role and policy name of each `PutRolePolicy` request sent to the IAM client bound in [koin], in order. */
        fun rolePolicyPuts(koin: Koin): List<Pair<String, String>> {
            val requests = argumentCaptor<PutRolePolicyRequest>()
            verify(bound(koin), atLeast(0)).putRolePolicy(requests.capture())
            return requests.allValues.map { it.roleName() to it.policyName() }
        }

        /**
         * Makes every `PutRolePolicy` request to the IAM client bound in [koin] fail with IAM's answer
         * refusing it, with [message] and HTTP 403, which the IAM retry does not retry.
         */
        fun refuseRolePolicyPuts(
            koin: Koin,
            message: String,
        ) {
            doThrow(
                IamException
                    .builder()
                    .message(message)
                    .statusCode(HTTP_FORBIDDEN)
                    .build(),
            ).whenever(bound(koin))
                .putRolePolicy(any<PutRolePolicyRequest>())
        }

        /** An [InOrder] over the IAM client bound in [koin], then [other]. */
        fun inOrderWith(
            koin: Koin,
            other: Any,
        ): InOrder = inOrder(bound(koin), other)

        /** Verifies, in this order, that the IAM client bound in [koin] received at least one `PutRolePolicy` request. */
        fun InOrder.verifyRolePolicyPut(koin: Koin) {
            this.verify(bound(koin), atLeastOnce()).putRolePolicy(any<PutRolePolicyRequest>())
        }
    }

    /** Mocked EMR clients: step lookups. */
    object Emr {
        /**
         * Binds the real [EMRSparkService] over an EMR client whose every step lookup answers step
         * [stepId], named [stepName], in [state]. It writes logs under [logsDir], polls the final log
         * with no wait, and takes the rest of its collaborators from Koin.
         */
        fun sparkServiceModule(
            stepId: String,
            stepName: String,
            state: String,
            logsDir: Path,
        ): Module =
            module {
                single<SparkService> {
                    EMRSparkService(
                        stepClient(stepId, stepName, state),
                        get(),
                        get(),
                        get(),
                        get(),
                        finalLogPollInterval = Duration.ZERO,
                        logsDir = logsDir,
                    )
                }
            }

        private fun stepClient(
            stepId: String,
            stepName: String,
            state: String,
        ): EmrClient =
            mock<EmrClient>().also {
                whenever(it.describeStep(any<DescribeStepRequest>())).thenReturn(
                    DescribeStepResponse
                        .builder()
                        .step(
                            Step
                                .builder()
                                .id(stepId)
                                .name(stepName)
                                .status(StepStatus.builder().state(StepState.fromValue(state)).build())
                                .build(),
                        ).build(),
                )
            }
    }
}
