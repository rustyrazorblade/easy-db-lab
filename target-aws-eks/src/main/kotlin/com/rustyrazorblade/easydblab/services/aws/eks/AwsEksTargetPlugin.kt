package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksDestination
import com.rustyrazorblade.easydblab.configuration.eks.awsEksProfileSerializers
import com.rustyrazorblade.easydblab.configuration.eks.awsEksStateSerializers
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.events.eks.eksEventSerializers
import com.rustyrazorblade.easydblab.providers.aws.AWSClientFactory
import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import com.rustyrazorblade.easydblab.providers.aws.DefaultAWSClientFactory
import com.rustyrazorblade.easydblab.services.aws.AwsCredentialSetup
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterProvisioning
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterTeardown
import com.rustyrazorblade.easydblab.services.lifecycle.StatusSections
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.plus
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

/**
 * The AWS EKS target as the core's [com.rustyrazorblade.easydblab.configuration.TargetPlugins]
 * registry finds it, through this module's `META-INF/services` entry.
 *
 * It is a preview: `profile setup`, `init`, `up`, `status` and `down` work, but the database
 * commands do not yet, so it is not [complete] and the picker lists it only when the preview gate
 * names it. It is not a VM, so core asks no AxonOps or Tailscale question for it.
 *
 * Its [module] binds the three lifecycle ports, each built from one internal [EksServices], which
 * builds its own AWS clients from the profile's EKS destination.
 *
 * It sits beside the flow, not in `configuration/eks`, because its setup module builds the flow and
 * its AWS clients, and `configuration` depends on neither `services` nor `providers`.
 */
class AwsEksTargetPlugin : TargetPlugin {
    override val type: String = AwsEksDestination.TYPE

    override val displayName: String = AwsEksDestination.DISPLAY_NAME

    override val complete: Boolean = false

    override val initAvailable: Boolean = true

    override val isVm: Boolean = false

    override val serializers: SerializersModule = awsEksProfileSerializers + awsEksStateSerializers + eksEventSerializers

    /** The lifecycle ports `init`, `up`, `status` and `down` take the managed path on. */
    override fun module(target: Target?): Module =
        module {
            single { EksServices(get(), get(), get(), get()) }
            single<ClusterProvisioning> { EksClusterProvisioning { get<EksServices>().parts } }
            single<ClusterTeardown> { EksClusterTeardown { get<EksServices>().parts } }
            single<StatusSections> { EksStatusSections { get<EksServices>().api } }
        }

    /** The EKS flow and the AWS client factory it builds its STS and S3 clients from; nothing is built until setup asks. */
    override fun setupModule(): Module =
        module {
            single<AWSClientFactory> { DefaultAWSClientFactory() }
            single<ProfileSetupFlow>(named(AwsEksDestination.TYPE)) {
                val policies = { accountId: String -> AWSPolicy.UserIAM.load(accountId, AWSPolicy.UserIAM.EKS_SETUP_NAMES) }
                AwsEksProfileSetupFlow(
                    credentialSetup = AwsCredentialSetup(get(), get(), get(), get(), policies),
                    awsClientFactory = get(),
                    profileStore = get(),
                    eventBus = get(),
                    context = get(),
                )
            }
        }
}
