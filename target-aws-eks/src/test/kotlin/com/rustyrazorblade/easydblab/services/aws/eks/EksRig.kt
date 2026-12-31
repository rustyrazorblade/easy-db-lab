package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.LegacyStateRead
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInitConfig
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksLocation
import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.RecordingEventListener
import com.rustyrazorblade.easydblab.providers.aws.IamRoleAdmin
import com.rustyrazorblade.easydblab.providers.aws.VpcInfrastructure
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterRoles
import com.rustyrazorblade.easydblab.providers.aws.eks.EksLaunchTemplates
import com.rustyrazorblade.easydblab.providers.aws.eks.EksPermissionErrors
import com.rustyrazorblade.easydblab.providers.aws.eks.IamEksClusterRoles
import com.rustyrazorblade.easydblab.services.lifecycle.CurrentCluster
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownOutcome
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownRequest
import io.github.resilience4j.retry.RetryConfig
import java.io.File
import java.time.Duration
import java.time.Instant

/** A poll clock that a sleep moves forward, so a wait runs at once and a timeout is reached by counting. */
class ManualPollClock : EksPollClock {
    var elapsed: Duration = Duration.ZERO
        private set
    var sleeps = 0
        private set

    override fun now(): Instant = Instant.EPOCH.plus(elapsed)

    override fun sleep(duration: Duration) {
        sleeps++
        elapsed = elapsed.plus(duration)
    }
}

/** An in-memory [EksNetwork]: one VPC per `ensure`, found again by its cluster id tag. */
class FakeEksNetwork(
    private val log: MutableList<String>,
) : EksNetwork {
    /** The VPCs, by id, with the cluster id each is tagged with. */
    val vpcs = mutableMapOf<String, String>()
    var lastRequest: EksNetworkRequest? = null
        private set
    var failEnsure: RuntimeException? = null
    var teardownErrors: List<String> = emptyList()
    private var next = 0

    override fun ensure(
        request: EksNetworkRequest,
        record: (vpcId: String, cidr: String) -> Unit,
    ): VpcInfrastructure {
        log += "EnsureNetwork"
        lastRequest = request
        val vpcId =
            request.recordedVpcId ?: "vpc-${++next}".also {
                vpcs[it] = request.clusterId
                record(it, CIDR)
            }
        failEnsure?.let { throw it }
        return VpcInfrastructure(vpcId, listOf("subnet-a", "subnet-b"), "sg-cluster", "igw-1")
    }

    override fun vpcsTaggedWith(clusterId: String): List<String> = vpcs.filterValues { it == clusterId }.keys.toList()

    override fun exists(vpcId: String): Boolean = vpcId in vpcs

    override fun teardown(vpcId: String): List<String> {
        log += "DeleteVpc"
        if (teardownErrors.isNotEmpty()) return teardownErrors
        vpcs -= vpcId
        return emptyList()
    }

    private companion object {
        const val CIDR = "10.0.0.0/16"
    }
}

/** An in-memory [EksLaunchTemplates], with a queue of failures for its delete. */
class FakeEksTemplates(
    private val log: MutableList<String>,
) : EksLaunchTemplates {
    val templates = mutableMapOf<String, Map<String, String>>()
    val deleteFailures = ArrayDeque<RuntimeException>()

    override fun ensure(
        name: String,
        tags: Map<String, String>,
    ) {
        log += "EnsureLaunchTemplate"
        templates.putIfAbsent(name, tags)
    }

    override fun exists(name: String): Boolean = name in templates

    override fun delete(name: String) {
        log += "DeleteLaunchTemplate"
        deleteFailures.removeFirstOrNull()?.let { throw it }
        templates -= name
    }
}

/**
 * The AWS an EKS scenario sets up before the command under test runs. [EksRig] runs it on fakes,
 * and the policy coverage test on the SDK clients.
 */
interface EksWorld {
    val eks: RecordingEksApi
    val iam: InMemoryIam

    /** This machine's public address as a `/32`. */
    var callerCidr: String

    /** Runs a whole `up`, then forgets every call it made. */
    fun upAlreadyRan()

    /** The next launch template delete fails with [failure]. */
    fun failLaunchTemplateDelete(failure: RuntimeException)
}

/**
 * The EKS lifecycle on fakes and a real state file under [dir]: a recording EKS, an in-memory
 * IAM behind the real role adapter, a fake launch template and VPC, and a manual poll clock. Every
 * fake writes to one [log], so a test can assert the order of calls across them.
 */
class EksRig(
    dir: File,
    val init: AwsEksInitConfig = DEFAULT_INIT,
    name: String = NAME,
) : EksWorld {
    companion object {
        const val NAME = "demo"
        const val REGION = "us-west-2"
        const val CLUSTER_ID = "c0ffee00-1111-2222-3333-444455556666"
        const val CLUSTER = "edl-eks-demo-c0ffee00"
        const val NODE_GROUP = "edl-eks-demo-c0ffee00-db"
        const val CLUSTER_ROLE = "edl-eks-c0ffee00-cluster"
        const val NODE_ROLE = "edl-eks-c0ffee00-node"
        const val CALLER_CIDR = "203.0.113.7/32"
        const val OWNER = "owner@example.com"
        val DEFAULT_INIT = AwsEksInitConfig("m5.xlarge", 3, EksConstants.AMI_TYPE_X86, listOf("a", "b", "c"), tags = mapOf("team" to "lab"))

        /** A retry with no pause, so a test of the IAM propagation retry does not sleep. */
        val NO_WAIT_RETRY: RetryConfig =
            RetryConfig
                .custom<Any>()
                .maxAttempts(3)
                .waitDuration(Duration.ZERO)
                .build()

        /** The format the EKS plugin's serializers read and write. */
        fun format(): ClusterStateFormat = ClusterStateFormat(AwsEksTargetPlugin().serializers, LegacyStateRead { it })

        /** The settings every rig runs with: `m7g` types are arm, and the caller's address comes from [callerCidr]. */
        fun settings(callerCidr: () -> String): EksSettings =
            EksSettings(
                region = REGION,
                ownerEmail = { OWNER },
                callerCidr = callerCidr,
                architecture = { if (it.startsWith("m7g")) Arch.ARM64 else Arch.AMD64 },
                token = { "k8s-aws-v1.token-for-$it" },
                retryBase = NO_WAIT_RETRY,
            )

        /** The state of the cluster [name] before its first `up`, with the [init] settings saved. */
        fun initialState(
            name: String,
            init: AwsEksInitConfig,
        ): ClusterState =
            ClusterState(
                name = name,
                initConfig = InitConfig(name = name, target = init),
                target = Target(AwsEksLocation(REGION)),
                clusterId = CLUSTER_ID,
            )
    }

    val log = mutableListOf<String>()
    override val eks = RecordingEksApi(log)
    override val iam = InMemoryIam(log = log)
    val roles: EksClusterRoles = IamEksClusterRoles(iam.client, IamRoleAdmin(iam.client))
    val templates = FakeEksTemplates(log)
    val network = FakeEksNetwork(log)
    val clock = ManualPollClock()
    val eventBus = EventBus()
    val events = RecordingEventListener().also(eventBus::addListener)
    val stateManager = ClusterStateManager(File(dir, "state.json"), format())
    override var callerCidr = CALLER_CIDR

    val settings = settings { callerCidr }

    val parts =
        EksLifecycleParts(
            stateManager = stateManager,
            eventBus = eventBus,
            aws = EksAws(eks, roles, templates, network, EksWaits(eks, eventBus, clock)),
            settings = settings,
            permissions = EksPermissionErrors(eventBus),
        )

    val provisioning = EksClusterProvisioning(parts)
    val teardown = EksClusterTeardown(parts)

    init {
        stateManager.replace(initialState(name, init))
    }

    override fun upAlreadyRan() {
        provisioning.provision()
        log.clear()
    }

    override fun failLaunchTemplateDelete(failure: RuntimeException) {
        templates.deleteFailures.addLast(failure)
    }

    /** Runs `down` for the current cluster. */
    fun down(dryRun: Boolean = false): TeardownOutcome =
        teardown.teardown(TeardownRequest(dryRun = dryRun, force = true, scope = CurrentCluster))
}
