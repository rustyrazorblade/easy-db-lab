package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.services.ObjectStore
import com.rustyrazorblade.easydblab.services.aws.S3ObjectStore
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.localstack.LocalStackContainer
import org.testcontainers.utility.DockerImageName
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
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
 * the AWS modules reads and writes the buckets without the SDK: through [localStackObjectStore], the
 * S3 adapter over LocalStack, or through the bucket helpers in [LocalStackS3]. The AWS target's
 * bindings on it are `LocalStackAws` in `:target-aws`. The AWS modules' own tests build SDK clients
 * with [LocalStackClients].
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
    internal val s3: S3Client by lazy { LocalStackClients.s3Client() }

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
}
