package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksDestination
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.IamRoleAdmin
import com.rustyrazorblade.easydblab.providers.aws.RetryUtil
import com.rustyrazorblade.easydblab.providers.aws.credentialsProviderFor
import com.rustyrazorblade.easydblab.providers.aws.eks.Ec2EksLaunchTemplates
import com.rustyrazorblade.easydblab.providers.aws.eks.EksPermissionErrors
import com.rustyrazorblade.easydblab.providers.aws.eks.EksToken
import com.rustyrazorblade.easydblab.providers.aws.eks.IamEksClusterRoles
import com.rustyrazorblade.easydblab.providers.aws.eks.SdkEksApi
import com.rustyrazorblade.easydblab.services.ExternalIpService
import com.rustyrazorblade.easydblab.services.aws.ClusterVpc
import com.rustyrazorblade.easydblab.services.aws.EC2VpcService
import com.rustyrazorblade.easydblab.services.aws.InstanceTypeReader
import com.rustyrazorblade.easydblab.services.aws.VpcNetworks
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.eks.EksClient
import software.amazon.awssdk.services.iam.IamClient
import software.amazon.awssdk.services.sts.StsClient

/**
 * The EKS target's own AWS wiring, built from the active profile's EKS destination: its region,
 * credentials and SDK clients, the shared AWS VPC and IAM code on them, and the lifecycle parts.
 *
 * Internal and bound once, so no root binding can collide with it and nothing outside the plugin
 * resolves an SDK client from it. Every client is built on first use, so a command that never
 * reaches AWS (such as `status` before `up`) needs no credentials.
 */
internal class EksServices(
    private val stateManager: ClusterStateManager,
    private val eventBus: EventBus,
    private val externalIp: ExternalIpService,
    private val profiles: ProfileAccess,
) {
    private val destination: AwsEksDestination by lazy {
        profiles.current().destination as? AwsEksDestination
            ?: error("The active profile is not an AWS EKS profile")
    }
    private val region: Region by lazy { Region.of(destination.location.region) }
    private val credentials: AwsCredentialsProvider by lazy { credentialsProviderFor(destination.credentials) }

    private val eks: EksClient by lazy {
        EksClient
            .builder()
            .region(region)
            .credentialsProvider(credentials)
            .build()
    }
    private val ec2: Ec2Client by lazy {
        Ec2Client
            .builder()
            .region(region)
            .credentialsProvider(credentials)
            .build()
    }
    private val iam: IamClient by lazy {
        IamClient
            .builder()
            .region(region)
            .credentialsProvider(credentials)
            .build()
    }
    private val sts: StsClient by lazy {
        StsClient
            .builder()
            .region(region)
            .credentialsProvider(credentials)
            .build()
    }

    /** The EKS API on the SDK. */
    val api by lazy { SdkEksApi(eks, sts) }

    /** The parts provisioning and teardown are built from. */
    val parts: EksLifecycleParts by lazy {
        val vpcService = EC2VpcService(ec2, eventBus)
        val network =
            Ec2EksNetwork(
                vpcService = vpcService,
                clusterVpc = ClusterVpc(vpcService, eventBus, externalIp::getExternalIpAddress),
                networks = VpcNetworks(vpcService, eventBus),
            )
        val token = EksToken(credentials, region.id())
        val instanceTypes = InstanceTypeReader(ec2, region.id())
        EksLifecycleParts(
            stateManager = stateManager,
            eventBus = eventBus,
            aws =
                EksAws(
                    api = api,
                    roles = IamEksClusterRoles(iam, IamRoleAdmin(iam)),
                    templates = Ec2EksLaunchTemplates(ec2),
                    network = network,
                    waits = EksWaits(api, eventBus),
                ),
            settings =
                EksSettings(
                    region = region.id(),
                    ownerEmail = { profiles.current().email },
                    callerCidr = externalIp::getExternalCidr,
                    architecture = { type -> Arch.fromEc2(instanceTypes.describe(type).supportedArchitectures) },
                    token = token::mint,
                    retryBase = RetryUtil.createIAMRetryConfig(),
                ),
            permissions = EksPermissionErrors(eventBus),
        )
    }
}
