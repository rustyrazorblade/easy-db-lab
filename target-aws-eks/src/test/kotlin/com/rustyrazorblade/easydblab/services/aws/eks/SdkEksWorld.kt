package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInitConfig
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.IamRoleAdmin
import com.rustyrazorblade.easydblab.providers.aws.eks.Ec2EksLaunchTemplates
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterSpec
import com.rustyrazorblade.easydblab.providers.aws.eks.EksPermissionErrors
import com.rustyrazorblade.easydblab.providers.aws.eks.IamEksClusterRoles
import com.rustyrazorblade.easydblab.providers.aws.eks.SdkEksApi
import com.rustyrazorblade.easydblab.services.aws.ClusterVpc
import com.rustyrazorblade.easydblab.services.aws.EC2VpcService
import com.rustyrazorblade.easydblab.services.aws.VpcNetworks
import com.rustyrazorblade.easydblab.services.lifecycle.CurrentCluster
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownRequest
import software.amazon.awssdk.services.ec2.model.IpPermission
import java.io.File
import java.time.Duration

/**
 * The EKS lifecycle on the real SDK adapters: `SdkEksApi` on [SdkEks], the role adapter and
 * `IamRoleAdmin` on [InMemoryIam], and the launch template adapter, `EC2VpcService`, `ClusterVpc`
 * and `VpcNetworks` on [InMemoryEc2]. Every call any of them makes is recorded in [calls] as IAM
 * authorizes it, and by action name in [log].
 *
 * When the cluster is made, the world adds what EKS adds that `down` must remove: the cluster
 * security group and two network interfaces, tagged only with the EKS and VPC CNI cluster tags,
 * and the instance profile EKS puts the node role in.
 */
class SdkEksWorld(
    dir: File,
    init: AwsEksInitConfig = EksRig.DEFAULT_INIT,
) : EksWorld {
    private companion object {
        const val CALLER_IP = "203.0.113.7"
        const val EKS_CLUSTER_TAG = "aws:eks:cluster-name"
        const val CNI_CLUSTER_TAG = "cluster.k8s.amazonaws.com/name"
        const val NODE_INSTANCE_PROFILE = "eks-0ac9a1b2-1234-5678-9abc-def012345678"
        val SELF_INGRESS: IpPermission = IpPermission.builder().ipProtocol("-1").build()
    }

    val calls = AwsCallLog()
    val log = mutableListOf<String>()
    override val eks = RecordingEksApi(log)
    override val iam = InMemoryIam(calls = calls, log = log)
    val ec2 = InMemoryEc2(calls = calls, log = log)
    override var callerCidr = EksRig.CALLER_CIDR

    private val sdk = SdkEks(eks, calls)
    private val eventBus = EventBus()
    private val stateManager = ClusterStateManager(File(dir, "state.json"), EksRig.format())
    private val vpcService = EC2VpcService(ec2.client, eventBus, pollInterval = Duration.ofMillis(1))
    private val api = SdkEksApi(sdk.eks, sdk.sts)

    private val parts =
        EksLifecycleParts(
            stateManager = stateManager,
            eventBus = eventBus,
            aws =
                EksAws(
                    api = api,
                    roles = IamEksClusterRoles(iam.client, IamRoleAdmin(iam.client)),
                    templates = Ec2EksLaunchTemplates(ec2.client),
                    network =
                        Ec2EksNetwork(
                            vpcService = vpcService,
                            clusterVpc = ClusterVpc(vpcService, eventBus, externalIp = { CALLER_IP }),
                            networks = VpcNetworks(vpcService, eventBus),
                        ),
                    waits = EksWaits(api, eventBus, ManualPollClock()),
                ),
            settings = EksRig.settings { callerCidr },
            permissions = EksPermissionErrors(eventBus),
        )

    private val provisioning = EksClusterProvisioning(parts)
    private val teardown = EksClusterTeardown(parts)

    init {
        stateManager.replace(EksRig.initialState(EksRig.NAME, init))
        eks.onClusterCreated = ::addWhatEksMakes
    }

    /** Runs [command] on the current state; an `up` that fails throws, a `down` reports what it left. */
    fun run(command: EksCommand) {
        when (command) {
            EksCommand.UP -> provisioning.provision()
            EksCommand.DOWN -> teardown.teardown(TeardownRequest(dryRun = false, force = true, scope = CurrentCluster))
        }
    }

    override fun upAlreadyRan() {
        provisioning.provision()
        log.clear()
        calls.clear()
    }

    override fun failLaunchTemplateDelete(failure: RuntimeException) {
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
        iam.roles[EksRig.NODE_ROLE]?.instanceProfiles?.add(NODE_INSTANCE_PROFILE)
    }
}
