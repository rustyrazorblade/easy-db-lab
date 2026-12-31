package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.eks.AwsEksInfrastructure
import com.rustyrazorblade.easydblab.configuration.eks.eksInfrastructure
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.eks.EksApi
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterRoles
import com.rustyrazorblade.easydblab.providers.aws.eks.EksLaunchTemplates
import com.rustyrazorblade.easydblab.providers.aws.eks.EksPermissionErrors
import com.rustyrazorblade.easydblab.services.aws.ClusterVpc
import io.github.resilience4j.retry.RetryConfig

/**
 * The AWS code one EKS cluster's lifecycle runs on: the EKS API, the roles, the launch template,
 * the VPC `up` makes ([vpc]) and `down` removes ([network]), and the waits on EKS.
 */
data class EksAws(
    val api: EksApi,
    val roles: EksClusterRoles,
    val templates: EksLaunchTemplates,
    val vpc: ClusterVpc,
    val network: EksNetwork,
    val waits: EksWaits,
)

/**
 * The facts of the profile and this machine an EKS `up` needs, each read when it is used.
 *
 * @property region the profile's region
 * @property ownerEmail the profile's email, the value of the `Owner` tag
 * @property callerCidr this machine's public address as a `/32`
 * @property architecture the architecture of an instance type
 * @property token the bootstrap token for a cluster name
 * @property retryBase the attempts and pauses of the retry while IAM spreads a new role; the EKS code sets what is retried
 */
data class EksSettings(
    val region: String,
    val ownerEmail: () -> String,
    val callerCidr: () -> String,
    val architecture: (String) -> Arch,
    val token: (String) -> String,
    val retryBase: RetryConfig,
)

/**
 * Everything [EksClusterProvisioning], [EksClusterTeardown] and [EksStatusSections] are built
 * from: the state, the event bus, the AWS code, the settings, and the access-denied mapping.
 */
data class EksLifecycleParts(
    val stateManager: ClusterStateManager,
    val eventBus: EventBus,
    val aws: EksAws,
    val settings: EksSettings,
    val permissions: EksPermissionErrors,
) {
    /** Saves [change] of the recorded EKS infrastructure at once, and returns what was saved. */
    fun record(change: (AwsEksInfrastructure) -> AwsEksInfrastructure): AwsEksInfrastructure =
        stateManager
            .update { state ->
                state.updateInfrastructure { current ->
                    val recorded = current as? AwsEksInfrastructure ?: error("No EKS infrastructure is recorded in the cluster state")
                    change(recorded)
                }
            }.eksInfrastructure ?: error("No EKS infrastructure is recorded in the cluster state")
}
