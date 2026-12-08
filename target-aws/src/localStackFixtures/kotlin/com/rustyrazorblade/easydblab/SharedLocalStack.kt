package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.compactorlease.ConditionalObjects
import com.rustyrazorblade.easydblab.compactorlease.aws.S3ConditionalObjects
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity
import com.rustyrazorblade.easydblab.providers.aws.StsAccountIdentity
import com.rustyrazorblade.easydblab.services.CompactorLeaseSource
import com.rustyrazorblade.easydblab.services.ObjectStore
import com.rustyrazorblade.easydblab.services.aws.AwsS3BucketService
import com.rustyrazorblade.easydblab.services.aws.BucketRegion
import com.rustyrazorblade.easydblab.services.aws.S3CompactorLeaseSource
import com.rustyrazorblade.easydblab.services.aws.S3ObjectStore
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.localstack.LocalStackContainer
import org.testcontainers.utility.DockerImageName
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.DescribeKeyPairsRequest
import software.amazon.awssdk.services.ec2.model.Filter
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.sts.StsClient
import java.net.URI

/**
 * Single, JVM-wide LocalStack container shared by every integration test that needs S3, STS, EC2
 * or IAM (EC2's RunInstances looks up the instance profile it names in IAM).
 *
 * It applies the Testcontainers "singleton container" pattern: the container starts once, lazily,
 * on first access, and is reused across all test classes in the JVM. It is deliberately NOT
 * annotated with `@Testcontainers`/`@Container`, which would stop it at the end of the owning
 * test class; the Ryuk sidecar reaps it when the JVM exits, so this object never stops it. Because
 * one backend is shared across classes, tests scope their assertions to the resources they create.
 *
 * Every helper names only project types and plain values, never an AWS SDK type, so a test outside
 * the AWS module reads and writes the buckets without the SDK: through [localStackObjectStore], the
 * S3 adapter over LocalStack, through [conditionalObjects], or through the bucket helpers in [LocalStackS3]. The
 * AWS module's own tests build SDK clients from [endpoint], [region] and the keys.
 */
object SharedLocalStack {
    /**
     * 4.12 serves S3 conditional writes (`If-None-Match: *` and `If-Match`) without an auth token;
     * 3.0 ignored both headers, so the account compactor's lease contract could not run against it.
     */
    private const val IMAGE = "localstack/localstack:4.12"

    private const val LOCALSTACK_PORT = 4566
    private const val DEFAULT_BRIDGE = "bridge"
    private const val HTTP_OK = 200

    private val container: LocalStackContainer by lazy {
        LocalStackContainer(DockerImageName.parse(IMAGE))
            .withServices("s3", "sts", "ec2", "iam")
            .waitingFor(Wait.forHttp("/_localstack/health").forStatusCode(HTTP_OK))
            .apply { start() }
    }

    /** The S3 client on the container, for [LocalStackS3]. */
    internal val s3: S3Client by lazy { newS3Client() }

    /** The STS client on the container, built once for the JVM like [s3], so no Koin start leaks one. */
    private val sts: StsClient by lazy { StsClient.builder().local().build() }

    /** LocalStack's one endpoint for every service, as the host reaches it. */
    fun endpoint(): URI = container.endpoint

    /**
     * LocalStack's `host:port` on the default bridge, where every other container in the run reaches it.
     *
     * Do not reach it through `host.testcontainers.internal` and `Testcontainers.exposeHostPorts`.
     * That name comes from a JVM-wide sshd port forwarder. If the forwarder fails to start once (a
     * transient Docker error), Testcontainers still records the port as exposed: every later call
     * returns at once, and every later container starts without the name, so its DNS lookup fails.
     */
    fun networkAddress(): String {
        val networks = container.containerInfo.networkSettings.networks
        val bridge =
            checkNotNull(networks[DEFAULT_BRIDGE]) {
                "LocalStack is not on the default bridge network; its networks are ${networks.keys}"
            }
        return "${bridge.ipAddress}:$LOCALSTACK_PORT"
    }

    /** The access key LocalStack accepts. */
    fun accessKey(): String = container.accessKey

    /** The secret key LocalStack accepts. */
    fun secretKey(): String = container.secretKey

    /** The region LocalStack serves. */
    fun region(): String = container.region

    /**
     * Creates [bucket], tolerating a co-tenant test class that already created it in the shared
     * backend. Use a class-unique bucket name so classes do not share bucket contents.
     */
    fun createBucket(bucket: String) {
        try {
            s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build())
        } catch (_: BucketAlreadyOwnedByYouException) {
            // Created by an earlier call in this JVM; nothing to do.
        }
    }

    /** The production S3 object store over LocalStack, with the production retry policy. */
    fun localStackObjectStore(): ObjectStore = S3ObjectStore(s3)

    /** The lease agent's conditional-write store on [bucket], over LocalStack's S3. */
    fun conditionalObjects(bucket: String): ConditionalObjects = S3ConditionalObjects(s3, bucket)

    /**
     * The production compactor lease source over LocalStack. As in production, each read builds a
     * client for the region it is given and closes it afterwards; that region is appended to
     * [regionsAsked], so a test can check the caller asked for the bucket's region. LocalStack
     * serves every region from one endpoint, so the client is the same whatever the region.
     */
    fun compactorLeaseSource(regionsAsked: MutableList<String>): CompactorLeaseSource =
        S3CompactorLeaseSource(BucketRegion(s3)) { region ->
            regionsAsked += region
            newS3Client()
        }

    /** The names of the EC2 key pairs in [region] whose name is [keyName]. */
    fun keyPairNames(
        keyName: String,
        region: String = region(),
    ): List<String> =
        ec2Client(region).use { ec2 ->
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
                val identity = get<AccountIdentity>()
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
                    ): Ec2Client = ec2Client(region)

                    override fun createEc2ClientWithProfile(
                        profileName: String,
                        region: String,
                    ): Ec2Client = ec2Client(region)
                }
            }
        }

    /** A new path-style S3 client; LocalStack serves no virtual-host bucket names. */
    private fun newS3Client(): S3Client =
        S3Client
            .builder()
            .local()
            .forcePathStyle(true)
            .build()

    private fun ec2Client(region: String): Ec2Client =
        Ec2Client
            .builder()
            .local()
            .region(Region.of(region))
            .build()

    /** Points any AWS client builder at the shared container: its endpoint, region and credentials. */
    private fun <B : AwsClientBuilder<B, C>, C> B.local(): B =
        endpointOverride(container.endpoint)
            .region(Region.of(container.region))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(container.accessKey, container.secretKey)))
}
