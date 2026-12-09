package com.rustyrazorblade.easydblab

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.sts.StsClient

/**
 * AWS SDK clients for the shared LocalStack container, for the integration tests of the AWS modules
 * (`:aws-common`, `:target-aws`), which test the adapters against the SDK. They are built from
 * [SharedLocalStack]'s endpoint, region and keys. [SharedLocalStack] exposes no SDK type, and a
 * module without the SDK on its classpath (root) cannot compile a call to these.
 */
object LocalStackClients {
    /** A path-style S3 client; LocalStack serves no virtual-host bucket names. */
    fun s3Client(): S3Client =
        S3Client
            .builder()
            .local()
            .forcePathStyle(true)
            .build()

    /** An STS client. */
    fun stsClient(): StsClient = StsClient.builder().local().build()

    /** An IAM client; EC2's RunInstances looks up the instance profile it names here. */
    fun iamClient(): IamClient = IamClient.builder().local().build()

    /** An EC2 client in [region], the container's own region by default. Its user closes it. */
    fun ec2Client(region: String = SharedLocalStack.region()): Ec2Client =
        Ec2Client
            .builder()
            .local()
            .region(Region.of(region))
            .build()

    private fun <B : AwsClientBuilder<B, C>, C> B.local(): B =
        endpointOverride(SharedLocalStack.endpoint())
            .region(Region.of(SharedLocalStack.region()))
            .credentialsProvider(
                StaticCredentialsProvider.create(AwsBasicCredentials.create(SharedLocalStack.accessKey(), SharedLocalStack.secretKey())),
            )
}
