package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.sts.StsClient

/**
 * Factory interface for creating AWS clients.
 * Allows injection of mock clients during testing.
 */
interface AWSClientFactory {
    companion object {
        /**
         * Whether [region] is one the SDK knows (`Region.regions()`); false for a blank or misspelt
         * name. Callers outside the adapter hold a plain region name, so profile setup asks here
         * before any client is built. `Region.of` alone accepts any non-blank string. A region AWS
         * opens after the SDK release is refused until the SDK is upgraded.
         */
        fun isKnownRegion(region: String): Boolean = Region.regions().any { it.id() == region }
    }

    /**
     * Creates an [AccountIdentity] with the given credentials.
     *
     * @param accessKey AWS access key
     * @param secret AWS secret key
     * @param region AWS region name, for example us-west-2
     * @return account identity for those credentials
     */
    fun createAccountIdentity(
        accessKey: String,
        secret: String,
        region: String,
    ): AccountIdentity

    /**
     * Creates an [AccountIdentity] using an AWS profile from ~/.aws/credentials.
     *
     * @param profileName AWS profile name
     * @param region AWS region name, for example us-west-2
     * @return account identity for that profile
     */
    fun createAccountIdentityWithProfile(
        profileName: String,
        region: String,
    ): AccountIdentity

    /**
     * Creates an EC2 client with the given credentials.
     *
     * @param accessKey AWS access key
     * @param secret AWS secret key
     * @param region AWS region name, for example us-west-2
     * @return EC2 client
     */
    fun createEc2Client(
        accessKey: String,
        secret: String,
        region: String,
    ): Ec2Client

    /**
     * Creates an EC2 client using an AWS profile from ~/.aws/credentials.
     *
     * @param profileName AWS profile name
     * @param region AWS region name, for example us-west-2
     * @return EC2 client
     */
    fun createEc2ClientWithProfile(
        profileName: String,
        region: String,
    ): Ec2Client

    /**
     * Creates a [BucketOwnership] check with the given credentials.
     *
     * @param accessKey AWS access key
     * @param secret AWS secret key
     * @param region AWS region name, for example us-west-2
     */
    fun createBucketOwnership(
        accessKey: String,
        secret: String,
        region: String,
    ): BucketOwnership

    /**
     * Creates a [BucketOwnership] check using an AWS profile from ~/.aws/credentials.
     *
     * @param profileName AWS profile name
     * @param region AWS region name, for example us-west-2
     */
    fun createBucketOwnershipWithProfile(
        profileName: String,
        region: String,
    ): BucketOwnership

    /**
     * Creates an [S3BucketAdmin] for [credentials] in [region], holding its own S3 client, which
     * [S3BucketAdmin.close] closes. A setup that has just checked the credentials builds it, because
     * no Koin binding reads them yet.
     *
     * @param accountId the account [S3BucketAdmin.putBucketPolicy] names its role principals in
     */
    fun createBucketAdmin(
        credentials: AwsCredentials,
        region: String,
        accountId: String,
    ): S3BucketAdmin
}

/**
 * Default implementation that creates real AWS SDK clients.
 *
 * AWS SDK instrumentation is handled automatically by the OpenTelemetry Java agent.
 */
class DefaultAWSClientFactory : AWSClientFactory {
    override fun createAccountIdentity(
        accessKey: String,
        secret: String,
        region: String,
    ): AccountIdentity {
        val credentialsProvider =
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(accessKey, secret),
            )
        return createAccountIdentityWithProvider(credentialsProvider, Region.of(region))
    }

    override fun createAccountIdentityWithProfile(
        profileName: String,
        region: String,
    ): AccountIdentity {
        val credentialsProvider = ProfileCredentialsProvider.create(profileName)
        return createAccountIdentityWithProvider(credentialsProvider, Region.of(region))
    }

    override fun createEc2Client(
        accessKey: String,
        secret: String,
        region: String,
    ): Ec2Client {
        val credentialsProvider =
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(accessKey, secret),
            )
        return createEc2ClientWithProvider(credentialsProvider, Region.of(region))
    }

    override fun createEc2ClientWithProfile(
        profileName: String,
        region: String,
    ): Ec2Client {
        val credentialsProvider = ProfileCredentialsProvider.create(profileName)
        return createEc2ClientWithProvider(credentialsProvider, Region.of(region))
    }

    override fun createBucketOwnership(
        accessKey: String,
        secret: String,
        region: String,
    ): BucketOwnership =
        createBucketOwnershipWithProvider(
            StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secret)),
            Region.of(region),
        )

    override fun createBucketOwnershipWithProfile(
        profileName: String,
        region: String,
    ): BucketOwnership = createBucketOwnershipWithProvider(ProfileCredentialsProvider.create(profileName), Region.of(region))

    override fun createBucketAdmin(
        credentials: AwsCredentials,
        region: String,
        accountId: String,
    ): S3BucketAdmin {
        val s3Client =
            S3Client
                .builder()
                .region(Region.of(region))
                .credentialsProvider(credentialsProviderFor(credentials))
                .build()
        return S3BucketAdminClient(s3Client, { accountId }, s3Client)
    }

    private fun createBucketOwnershipWithProvider(
        credentialsProvider: AwsCredentialsProvider,
        region: Region,
    ): BucketOwnership =
        bucketOwnership(createStsClient(credentialsProvider, region)) {
            S3Client
                .builder()
                .region(region)
                .credentialsProvider(credentialsProvider)
                .build()
        }

    private fun createAccountIdentityWithProvider(
        credentialsProvider: AwsCredentialsProvider,
        region: Region,
    ): AccountIdentity = StsAccountIdentity(createStsClient(credentialsProvider, region))

    private fun createStsClient(
        credentialsProvider: AwsCredentialsProvider,
        region: Region,
    ): StsClient =
        StsClient
            .builder()
            .region(region)
            .credentialsProvider(credentialsProvider)
            .overrideConfiguration(ClientOverrideConfiguration.builder().build())
            .build()

    private fun createEc2ClientWithProvider(
        credentialsProvider: AwsCredentialsProvider,
        region: Region,
    ): Ec2Client {
        val overrideConfig = ClientOverrideConfiguration.builder().build()
        return Ec2Client
            .builder()
            .region(region)
            .credentialsProvider(credentialsProvider)
            .overrideConfiguration(overrideConfig)
            .build()
    }
}
