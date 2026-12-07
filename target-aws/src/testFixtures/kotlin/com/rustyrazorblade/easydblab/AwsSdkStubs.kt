package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.services.aws.BucketRegion
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.InOrder
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doThrow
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
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.PutBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.ec2.model.Tag as Ec2Tag
import software.amazon.awssdk.services.s3.model.Tag as S3Tag

/**
 * Stubs and readers over mocked AWS SDK clients, for the root module's tests, which name no SDK
 * type: each call stubs an answer, builds a real SDK failure, or reads back what the code under test
 * sent, in project or plain Kotlin types. A root test holds a client only by inferred type.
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
         * creates a new one with [keyMaterial].
         */
        fun keyPairClient(
            keyName: String,
            keyPairId: String,
            tags: Map<String, String>,
            keyMaterial: String,
        ): Ec2Client =
            mock<Ec2Client>().also { ec2 ->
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

        /** Makes every key pair lookup on [ec2] fail with EC2's [errorCode], at HTTP 400. */
        fun failKeyPairLookup(
            ec2: Ec2Client,
            errorCode: String,
        ) {
            whenever(ec2.describeKeyPairs(any<DescribeKeyPairsRequest>())).thenThrow(
                Ec2Exception
                    .builder()
                    .statusCode(HTTP_BAD_REQUEST)
                    .awsErrorDetails(AwsErrorDetails.builder().errorCode(errorCode).build())
                    .build(),
            )
        }

        /** Every `CreateTags` request sent to [ec2], in order. */
        fun resourceTaggings(ec2: Ec2Client): List<ResourceTagging> {
            val requests = argumentCaptor<CreateTagsRequest>()
            verify(ec2, atLeast(0)).createTags(requests.capture())
            return requests.allValues.map { request ->
                ResourceTagging(request.resources(), request.tags().associate { it.key() to it.value() })
            }
        }
    }

    /** Mocked S3 clients: bucket tag answers and the bucket requests sent. */
    object S3 {
        /** The tags one tagging request put on [bucket]. */
        data class BucketTagging(
            val bucket: String,
            val tags: Map<String, String>,
        )

        /** The S3 client bound in [koin]: the mocked one from [AwsTestModules.awsModule]. */
        fun bound(koin: Koin): S3Client = koin.get()

        /** Makes [s3] answer every bucket tag read with [tags]. */
        fun bucketTags(
            s3: S3Client,
            tags: Map<String, String>,
        ) {
            whenever(s3.getBucketTagging(any<GetBucketTaggingRequest>())).thenReturn(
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

        /** Makes every bucket tag read on [s3] throw [error]. */
        fun failBucketTagging(
            s3: S3Client,
            error: Throwable,
        ) {
            whenever(s3.getBucketTagging(any<GetBucketTaggingRequest>())).thenThrow(error)
        }

        /** The name of each bucket a `CreateBucket` request to [s3] asked for, in order. */
        fun createdBuckets(s3: S3Client): List<String> {
            val requests = argumentCaptor<CreateBucketRequest>()
            verify(s3, atLeast(0)).createBucket(requests.capture())
            return requests.allValues.map { it.bucket() }
        }

        /** The bucket of each `PutBucketPolicy` request sent to [s3], in order. */
        fun bucketPolicyPuts(s3: S3Client): List<String> {
            val requests = argumentCaptor<PutBucketPolicyRequest>()
            verify(s3, atLeast(0)).putBucketPolicy(requests.capture())
            return requests.allValues.map { it.bucket() }
        }

        /** Every `PutBucketTagging` request sent to [s3], in order. */
        fun bucketTaggings(s3: S3Client): List<BucketTagging> {
            val requests = argumentCaptor<PutBucketTaggingRequest>()
            verify(s3, atLeast(0)).putBucketTagging(requests.capture())
            return requests.allValues.map { request ->
                BucketTagging(request.bucket(), request.tagging().tagSet().associate { it.key() to it.value() })
            }
        }

        /** A real [BucketRegion] over an S3 client that places every bucket in [region]. */
        fun bucketRegion(region: String): BucketRegion =
            BucketRegion(
                mock<S3Client>().also {
                    whenever(it.getBucketLocation(any<GetBucketLocationRequest>()))
                        .thenReturn(GetBucketLocationResponse.builder().locationConstraint(region).build())
                },
            )
    }

    /** Mocked IAM clients: the `PutRolePolicy` requests sent, and their refusal. */
    object Iam {
        /** The IAM client bound in [koin]: the mocked one from [AwsTestModules.awsModule]. */
        fun bound(koin: Koin): IamClient = koin.get()

        /** The role and policy name of each `PutRolePolicy` request sent to [iam], in order. */
        fun rolePolicyPuts(iam: IamClient): List<Pair<String, String>> {
            val requests = argumentCaptor<PutRolePolicyRequest>()
            verify(iam, atLeast(0)).putRolePolicy(requests.capture())
            return requests.allValues.map { it.roleName() to it.policyName() }
        }

        /**
         * Makes every `PutRolePolicy` request to [iam] fail with IAM's answer refusing it, with [message]
         * and HTTP 403, which the IAM retry does not retry.
         */
        fun refuseRolePolicyPuts(
            iam: IamClient,
            message: String,
        ) {
            doThrow(
                IamException
                    .builder()
                    .message(message)
                    .statusCode(HTTP_FORBIDDEN)
                    .build(),
            ).whenever(iam)
                .putRolePolicy(any<PutRolePolicyRequest>())
        }

        /** Verifies, in this order, that [iam] received at least one `PutRolePolicy` request. */
        fun InOrder.verifyRolePolicyPut(iam: IamClient) {
            this.verify(iam, atLeastOnce()).putRolePolicy(any<PutRolePolicyRequest>())
        }
    }

    /** Mocked EMR clients: step lookups. */
    object Emr {
        /** Binds an EMR client whose every step lookup answers step [stepId], named [stepName], in [state]. */
        fun stepModule(
            stepId: String,
            stepName: String,
            state: String,
        ): Module =
            module {
                single<EmrClient> {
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
    }
}
