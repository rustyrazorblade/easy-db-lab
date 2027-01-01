package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedProfiles
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestinationAccess
import com.rustyrazorblade.easydblab.configuration.profile.aws.LegacyAwsProfileReader
import com.rustyrazorblade.easydblab.configuration.profile.aws.awsProfileSerializers
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity
import com.rustyrazorblade.easydblab.providers.aws.AwsErrorHandler
import com.rustyrazorblade.easydblab.providers.aws.AwsIamRoles
import com.rustyrazorblade.easydblab.providers.aws.BucketAnswer
import com.rustyrazorblade.easydblab.providers.aws.BucketOwnership
import com.rustyrazorblade.easydblab.providers.aws.IamRoles
import com.rustyrazorblade.easydblab.providers.aws.InstanceRolePolicies
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdminClient
import com.rustyrazorblade.easydblab.providers.aws.S3BucketOwnership
import com.rustyrazorblade.easydblab.providers.aws.StsAccountIdentity
import com.rustyrazorblade.easydblab.services.aws.AMIValidator
import com.rustyrazorblade.easydblab.services.aws.AwsKeyPairService
import com.rustyrazorblade.easydblab.services.aws.AwsS3BucketService
import com.rustyrazorblade.easydblab.services.aws.DataBucketTeardown
import com.rustyrazorblade.easydblab.services.aws.S3KitStore
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.DescribeKeyPairsRequest
import software.amazon.awssdk.services.ec2.model.DescribeKeyPairsResponse
import software.amazon.awssdk.services.ec2.model.KeyPairInfo
import software.amazon.awssdk.services.ec2.model.Tag
import software.amazon.awssdk.services.emr.EmrClient
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.opensearch.OpenSearchClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetBucketTaggingRequest
import software.amazon.awssdk.services.s3.model.GetBucketTaggingResponse
import software.amazon.awssdk.services.servicequotas.ServiceQuotasClient
import software.amazon.awssdk.services.sts.StsClient
import software.amazon.awssdk.services.sts.model.GetCallerIdentityRequest
import software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse
import java.io.File
import software.amazon.awssdk.services.s3.model.Tag as S3Tag

/**
 * The AWS half of the test Koin modules: the AWS bindings over mocked SDK clients, so the real
 * adapter logic runs while no AWS API call is made, and the test context and profile store they
 * read. The root module's tests load [awsModule] with their own core modules; this module's own
 * tests load both through their Koin test base. No function here names an SDK type, so a test
 * outside the AWS module uses them without the SDK.
 */
object AwsTestModules {
    /** The account every mocked STS call answers with. */
    const val TEST_ACCOUNT_ID = "123456789012"

    /**
     * A fresh test [Context] over [tempDir] with the built-in profile, the real profile store over
     * the context's profile directory, which [TestContextFactory] seeded with [TestProfiles.profile],
     * and the real readers of the profile files over the context's directories. Change the profile
     * with `replace` or `update`, never a Koin override.
     */
    fun contextModule(tempDir: File): Module {
        val testContext = TestContextFactory.createTestContext(tempDir)
        return module {
            single<Context> { testContext }
            single { testContext.activeProfile }
            single { TestProfiles.store(get<Context>().profileDir) }
            single {
                SavedProfiles(
                    get<Context>().profilesDir,
                    awsProfileSerializers,
                    LegacyAwsProfileReader(),
                )
            }
            single { ProfileFileCheck(get<Context>().easyDbLabUserDirectory) }
            single { WorkspaceLocalStateFile(get<Context>().workingDirectory) }
            single { AccountDefaultProfile(get<Context>().easyDbLabUserDirectory) }
            single<ProfileAccess> {
                val store = get<ProfileStore>()
                ProfileAccess { store.load() }
            }
        }
    }

    /**
     * The AWS bindings over mocked SDK clients: the destination read from the test profile, the real
     * account identity, IAM roles, bucket service and key-pair service over a mocked STS, IAM, S3 and
     * EC2, the real kit store, and a mocked AMI validator.
     */
    fun awsModule(): Module =
        module {
            // The AWS destination, read at each use from the real test profile store
            single<AwsDestinationAccess> { AwsDestinationAccess.from(get<ProfileAccess>()) }

            single { mock<IamClient>() }
            // A bucket that exists answers GetBucketTagging; an empty set is what a fresh one returns.
            single { emptyTagSetS3Client() }
            single { callerIdentityStsClient() }

            single<AccountIdentity> { StsAccountIdentity(get<StsClient>()) }
            single<IamRoles> { AwsIamRoles(get<IamClient>(), get<AccountIdentity>()) }
            single { InstanceRolePolicies(get<IamRoles>()) }

            // The kit storage contract: the real S3 adapter, which only renders the cluster state
            single<KitStore> { S3KitStore() }

            single<AWSClientFactory> {
                // The STS client is shared by the whole test, so the identity a caller closes must not close it.
                val sharedIdentity = get<AccountIdentity>()
                val identity =
                    object : AccountIdentity by sharedIdentity {
                        override fun close() = Unit
                    }
                val shared = S3BucketOwnership(get<S3Client>(), identity)
                // The S3 client is shared by the whole test, so the check the flow closes must not close it.
                val ownership =
                    object : BucketOwnership {
                        override fun answer(bucketName: String): BucketAnswer = shared.answer(bucketName)
                    }
                object : AWSClientFactory {
                    override fun createAccountIdentity(
                        accessKey: String,
                        secret: String,
                        region: String,
                    ): AccountIdentity = identity

                    override fun createAccountIdentityWithProfile(
                        profileName: String,
                        region: String,
                    ): AccountIdentity = identity

                    override fun createEc2Client(
                        accessKey: String,
                        secret: String,
                        region: String,
                    ): Ec2Client = markedKeyPairEc2()

                    override fun createEc2ClientWithProfile(
                        profileName: String,
                        region: String,
                    ): Ec2Client = markedKeyPairEc2()

                    override fun createBucketOwnership(
                        accessKey: String,
                        secret: String,
                        region: String,
                    ): BucketOwnership = ownership

                    override fun createBucketOwnershipWithProfile(
                        profileName: String,
                        region: String,
                    ): BucketOwnership = ownership

                    override fun createBucketAdmin(
                        credentials: AwsCredentials,
                        region: String,
                        accountId: String,
                    ): S3BucketAdmin = S3BucketAdminClient(get<S3Client>(), { accountId })
                }
            }

            // Mocked so no test validates an AMI
            single { mock<AMIValidator>() }

            single { AwsS3BucketService(get<S3Client>(), get<AccountIdentity>()) }
            single<S3BucketAdmin> { get<AwsS3BucketService>() }

            // Built when a command first asks for one, so a test can still swap the bucket service
            factory { DataBucketTeardown(get(), get()) }
            factory { AwsKeyPairService(get(), get(), AwsErrorHandler(), get<ProfileStore>()) }
        }

    /**
     * A plain mock for every SDK client the production AWS modules bind, for a test that resolves
     * the production wiring and must make no AWS call. Load it after the production modules.
     */
    fun mockedSdkClientsModule(): Module =
        module {
            single<IamClient> { mock() }
            single<Ec2Client> { mock() }
            single<S3Client> { mock() }
            single<StsClient> { mock() }
            single<EmrClient> { mock() }
            single<OpenSearchClient> { mock() }
            single<ServiceQuotasClient> { mock() }
        }

    /**
     * Fixed test credentials in place of the profile's provider, for a test that builds the production
     * AWS clients (they make no call until used). Load it after the production modules.
     */
    fun staticCredentialsModule(): Module =
        module {
            single<AwsCredentialsProvider> {
                StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIATEST", "test-secret"))
            }
        }

    /**
     * A mocked EC2 client whose key pair already carries both marker tags, so the key-pair
     * backfill `up` and the image builds run finds nothing to add.
     */
    private fun markedKeyPairEc2(): Ec2Client =
        mock<Ec2Client>().also { ec2 ->
            val keyPair =
                KeyPairInfo
                    .builder()
                    .keyName("test-key")
                    .keyPairId("key-test")
                    .tags(
                        Constants.Vpc.MARKER_TAGS.map { (key, value) ->
                            Tag
                                .builder()
                                .key(key)
                                .value(value)
                                .build()
                        },
                    ).build()
            whenever(ec2.describeKeyPairs(any<DescribeKeyPairsRequest>()))
                .thenReturn(DescribeKeyPairsResponse.builder().keyPairs(keyPair).build())
        }

    /** An S3 client whose bucket exists: GetBucketTagging answers an empty set, as a fresh bucket does. */
    private fun emptyTagSetS3Client(): S3Client =
        mock<S3Client>().also { s3 ->
            whenever(s3.getBucketTagging(any<GetBucketTaggingRequest>()))
                .thenReturn(GetBucketTaggingResponse.builder().tagSet(emptyList<S3Tag>()).build())
        }

    /** An STS client that answers every GetCallerIdentity with the test account. */
    private fun callerIdentityStsClient(): StsClient =
        mock<StsClient>().also { mockSts ->
            val response =
                GetCallerIdentityResponse
                    .builder()
                    .account(TEST_ACCOUNT_ID)
                    .arn("arn:aws:iam::$TEST_ACCOUNT_ID:user/test")
                    .userId("AIDATEST123")
                    .build()
            whenever(mockSts.getCallerIdentity(any<GetCallerIdentityRequest>())).thenReturn(response)
        }
}
