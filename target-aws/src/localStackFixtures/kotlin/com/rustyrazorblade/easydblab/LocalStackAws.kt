package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity
import com.rustyrazorblade.easydblab.providers.aws.BucketAnswer
import com.rustyrazorblade.easydblab.providers.aws.BucketOwnership
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdmin
import com.rustyrazorblade.easydblab.providers.aws.S3BucketAdminClient
import com.rustyrazorblade.easydblab.providers.aws.S3BucketOwnership
import com.rustyrazorblade.easydblab.providers.aws.StsAccountIdentity
import com.rustyrazorblade.easydblab.services.CompactorLeaseSource
import com.rustyrazorblade.easydblab.services.aws.AwsS3BucketService
import com.rustyrazorblade.easydblab.services.aws.BucketRegion
import com.rustyrazorblade.easydblab.services.aws.S3CompactorLeaseSource
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.DescribeKeyPairsRequest
import software.amazon.awssdk.services.ec2.model.Filter
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.sts.StsClient

/**
 * The AWS target's bindings and services on the shared [SharedLocalStack] container.
 *
 * The container and its S3-only helpers are in `:aws-common`; what is here names a class of the AWS
 * target (the account bucket service, the compactor lease source, EC2 key pairs). Like
 * [SharedLocalStack], every helper names only project types and plain values, never an AWS SDK
 * type, so a root test uses them without the SDK.
 */
object LocalStackAws {
    /** The S3 and STS clients on the container, built once for the JVM, so no Koin start leaks one. */
    private val s3: S3Client by lazy { LocalStackClients.s3Client() }
    private val sts: StsClient by lazy { LocalStackClients.stsClient() }

    /**
     * The production compactor lease source over LocalStack. As in production, each read builds a
     * client for the region it is given and closes it afterwards; that region is appended to
     * [regionsAsked], so a test can check the caller asked for the bucket's region. LocalStack
     * serves every region from one endpoint, so the client is the same whatever the region.
     */
    fun compactorLeaseSource(regionsAsked: MutableList<String>): CompactorLeaseSource =
        S3CompactorLeaseSource(BucketRegion(s3)) { region ->
            regionsAsked += region
            LocalStackClients.s3Client()
        }

    /** The names of the EC2 key pairs in [region] whose name is [keyName]. */
    fun keyPairNames(
        keyName: String,
        region: String = SharedLocalStack.region(),
    ): List<String> =
        LocalStackClients.ec2Client(region).use { ec2 ->
            ec2
                .describeKeyPairs(
                    DescribeKeyPairsRequest
                        .builder()
                        .filters(
                            Filter
                                .builder()
                                .name("key-name")
                                .values(keyName)
                                .build(),
                        ).build(),
                ).keyPairs()
                .map { it.keyName() }
        }

    /**
     * The AWS bindings a command needs, on LocalStack: the S3 and STS clients, the real account
     * identity and bucket service over them, and an [AWSClientFactory] whose EC2 clients reach
     * LocalStack in the region asked for. LocalStack's IAM is limited, so the IAM client is a mock.
     * A test loads it after the core test modules, so these replace the mocked AWS bindings.
     */
    fun awsModule(): Module =
        module {
            single { s3 }
            single<StsClient> { sts }
            single<IamClient> { mock() }
            single<AccountIdentity> { StsAccountIdentity(get<StsClient>()) }
            single { AwsS3BucketService(get<S3Client>(), get<AccountIdentity>()) }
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

                    // Each EC2 client is new, since its user closes it.
                    override fun createEc2Client(
                        accessKey: String,
                        secret: String,
                        region: String,
                    ): Ec2Client = LocalStackClients.ec2Client(region)

                    override fun createEc2ClientWithProfile(
                        profileName: String,
                        region: String,
                    ): Ec2Client = LocalStackClients.ec2Client(region)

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
        }
}
