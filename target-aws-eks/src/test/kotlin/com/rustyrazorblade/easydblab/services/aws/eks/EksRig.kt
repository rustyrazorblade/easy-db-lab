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
import com.rustyrazorblade.easydblab.configuration.eks.EksEndpointAccess
import com.rustyrazorblade.easydblab.configuration.eks.eks
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.providers.aws.IamRoleAdmin
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterRoles
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksLaunchTemplates
import com.rustyrazorblade.easydblab.providers.aws.eks.EksPermissionErrors
import com.rustyrazorblade.easydblab.providers.aws.eks.SdkEksApi
import com.rustyrazorblade.easydblab.services.aws.ClusterVpc
import com.rustyrazorblade.easydblab.services.aws.EC2VpcService
import com.rustyrazorblade.easydblab.services.aws.VpcNetworks
import com.rustyrazorblade.easydblab.services.lifecycle.CurrentCluster
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownOutcome
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownRequest
import io.github.resilience4j.retry.RetryConfig
import software.amazon.awssdk.services.ec2.model.IpPermission
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * A clock that each look moves forward by one [step], except the first, as if the poll had slept
 * [step] between looks. With a zero poll interval a wait runs at once, and a timeout is reached by
 * counting looks.
 */
class LookClock(
    private val step: Duration = EksConstants.POLL_INTERVAL,
) : Clock() {
    var elapsed: Duration = Duration.ZERO
        private set
    private var looked = false

    /** One look: the time moves by [step] when an earlier look was made. */
    fun look() {
        if (looked) elapsed = elapsed.plus(step)
        looked = true
    }

    override fun instant(): Instant = Instant.EPOCH.plus(elapsed)

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this
}

/**
 * The EKS lifecycle on the real SDK adapters and a real state file under [dir]: `SdkEksApi` on
 * [SdkEks] over a scripted [RecordingEksApi], the role code and `IamRoleAdmin` on [InMemoryIam],
 * and the launch template code, `EC2VpcService`, `ClusterVpc` and `VpcNetworks` on [InMemoryEc2],
 * with a [LookClock] and no pause between looks. Every call any of them makes is recorded in [calls] as IAM authorizes
 * it, and by action name in one [log], so a test can assert the order of calls across them.
 *
 * When the cluster is made, the rig adds what EKS adds that `down` must remove: the cluster
 * security group and two network interfaces, tagged only with the EKS and VPC CNI cluster tags,
 * and the instance profile EKS puts the node role in.
 */
class EksRig(
    dir: File,
    init: AwsEksInitConfig = DEFAULT_INIT,
) {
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
        val DEFAULT_INIT =
            AwsEksInitConfig(
                "m5.xlarge",
                3,
                EksConstants.AMI_TYPE_X86,
                listOf("a", "b", "c"),
                EksConstants.DEFAULT_ENDPOINT_ACCESS,
                mapOf("team" to "lab"),
            )

        private const val EKS_CLUSTER_TAG = "aws:eks:cluster-name"
        private const val CNI_CLUSTER_TAG = "cluster.k8s.amazonaws.com/name"
        private const val NODE_INSTANCE_PROFILE = "eks-0ac9a1b2-1234-5678-9abc-def012345678"
        private val SELF_INGRESS: IpPermission = IpPermission.builder().ipProtocol("-1").build()

        /** A retry with no pause, so a test of the IAM propagation retry does not sleep. */
        private val NO_WAIT_RETRY: RetryConfig =
            RetryConfig
                .custom<Any>()
                .maxAttempts(3)
                .waitDuration(Duration.ZERO)
                .build()

        /** The format the EKS plugin's serializers read and write. */
        fun format(): ClusterStateFormat = ClusterStateFormat(AwsEksTargetPlugin().serializers, LegacyStateRead { it })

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

    val calls = AwsCallLog()
    val log = mutableListOf<String>()
    val eks = RecordingEksApi(log)
    val iam = InMemoryIam(calls = calls, log = log)
    val ec2 = InMemoryEc2(calls = calls, log = log)
    val stateManager = ClusterStateManager(File(dir, "state.json"), format())

    /** This machine's public address as a `/32`. */
    var callerCidr = CALLER_CIDR

    /** Every event the lifecycle emitted, in order. */
    val events = mutableListOf<Event>()

    private val eventBus =
        EventBus().apply {
            addListener(
                object : EventListener {
                    override fun onEvent(envelope: EventEnvelope) {
                        events += envelope.event
                    }

                    override fun close() = Unit
                },
            )
        }
    private val vpcService = EC2VpcService(ec2.client, eventBus, pollInterval = Duration.ofMillis(1))
    private val api = SdkEks(eks, calls).let { SdkEksApi(it.eks, it.sts) }

    private val parts =
        EksLifecycleParts(
            stateManager = stateManager,
            eventBus = eventBus,
            aws =
                EksAws(
                    api = api,
                    roles = EksClusterRoles(iam.client, IamRoleAdmin(iam.client)),
                    templates = EksLaunchTemplates(ec2.client),
                    vpc = ClusterVpc(vpcService, eventBus, externalIp = { CALLER_CIDR.substringBefore('/') }),
                    network = EksNetwork(vpcService, VpcNetworks(vpcService, eventBus)),
                    waits = EksWaits(api, eventBus, LookClock().also { clock -> eks.onDescribe = clock::look }, Duration.ZERO),
                ),
            settings =
                EksSettings(
                    region = REGION,
                    ownerEmail = { OWNER },
                    callerCidr = { callerCidr },
                    architecture = { if (it.startsWith("m7g")) Arch.ARM64 else Arch.AMD64 },
                    token = { "k8s-aws-v1.token-for-$it" },
                    retryBase = NO_WAIT_RETRY,
                ),
            permissions = EksPermissionErrors(eventBus),
        )

    val provisioning = EksClusterProvisioning(parts)
    private val teardown = EksClusterTeardown(parts)

    init {
        stateManager.replace(initialState(NAME, init))
        eks.onClusterCreated = ::addWhatEksMakes
    }

    /** Runs [command] on the current state; an `up` that fails throws, a `down` reports what it left. */
    fun run(command: EksCommand) {
        when (command) {
            EksCommand.UP -> provisioning.provision()
            EksCommand.DOWN -> down()
        }
    }

    /** Runs `down` for the current cluster. */
    fun down(dryRun: Boolean = false): TeardownOutcome =
        teardown.teardown(TeardownRequest(dryRun = dryRun, force = true, scope = CurrentCluster))

    /** Runs a whole `up`, then forgets every call it made and every event it emitted. */
    fun upAlreadyRan() {
        provisioning.provision()
        log.clear()
        calls.clear()
        events.clear()
    }

    /** Records the init settings of `init --no-open`, so the endpoint accepts only [callerCidr]. */
    fun narrowEndpoint() {
        stateManager.update { state ->
            val initConfig = state.initConfig ?: error("the rig always saves init settings")
            val init = initConfig.eks ?: error("the rig always saves EKS init settings")
            state.initConfig = initConfig.copy(target = init.copy(endpointAccess = EksEndpointAccess.CALLER))
        }
    }

    /** The next launch template delete fails with [failure]. */
    fun failLaunchTemplateDelete(failure: RuntimeException) {
        ec2.failNext("DeleteLaunchTemplate", failure)
    }

    private fun addWhatEksMakes(spec: EksClusterSpec) {
        val vpcId = ec2.resources.getValue(spec.subnetIds.first()).vpcId
        val eksTags = mapOf(EKS_CLUSTER_TAG to spec.name, "kubernetes.io/cluster/${spec.name}" to "owned")
        ec2.seed("security-group", vpcId, eksTags, mapOf("group-name" to "eks-cluster-sg-${spec.name}-1234567890")).apply {
            ingress += SELF_INGRESS
            egress += InMemoryEc2.ALL_EGRESS
        }
        ec2.seed("network-interface", vpcId, mapOf(EKS_CLUSTER_TAG to spec.name), mapOf("status" to "available"))
        ec2.seed("network-interface", vpcId, mapOf(CNI_CLUSTER_TAG to spec.name), mapOf("status" to "available"))
        iam.roles[NODE_ROLE]?.instanceProfiles?.add(NODE_INSTANCE_PROFILE)
    }
}
