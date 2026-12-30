package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.AwsTimeoutException
import com.rustyrazorblade.easydblab.providers.aws.InternetGatewayId
import com.rustyrazorblade.easydblab.providers.aws.RouteTableId
import com.rustyrazorblade.easydblab.providers.aws.SecurityGroupId
import com.rustyrazorblade.easydblab.providers.aws.SubnetId
import com.rustyrazorblade.easydblab.providers.aws.VpcId
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import io.github.oshai.kotlinlogging.KotlinLogging
import software.amazon.awssdk.core.exception.SdkException

private val log = KotlinLogging.logger {}

/**
 * The network resources of one VPC that a teardown removes: no instances, EMR clusters or
 * OpenSearch domains, which each target ends before the network goes.
 *
 * @property ownsVpc false when the VPC belongs to the user (`init --vpc`): only the listed
 *   resources go, the network interface wait covers only [subnetIds], and the VPC is kept.
 * @property deleteAvailableEnis true to delete the VPC's detached (`available`) network
 *   interfaces after the wait, for a target whose own services leave some behind. It deletes
 *   them VPC-wide, so it requires [ownsVpc]: a user's VPC may hold interfaces that are not ours.
 */
data class VpcNetworkResources(
    val vpcId: VpcId,
    val vpcName: String? = null,
    val securityGroupIds: List<SecurityGroupId> = emptyList(),
    val subnetIds: List<SubnetId> = emptyList(),
    val internetGatewayId: InternetGatewayId? = null,
    val routeTableIds: List<RouteTableId> = emptyList(),
    val ownsVpc: Boolean = true,
    val deleteAvailableEnis: Boolean = false,
) {
    init {
        require(ownsVpc || !deleteAvailableEnis) {
            "deleteAvailableEnis deletes every detached interface in VPC $vpcId, so it needs a VPC the cluster owns"
        }
    }
}

/**
 * Finds and tears down a VPC's network, the part of a teardown every AWS target shares.
 *
 * [teardown] waits for the network interfaces to clear, then removes the security groups (rules
 * first), route tables, subnets, internet gateway and, when the VPC is owned, the VPC. Each step
 * runs under [guardedTeardownStep], so one failed step adds an error and the rest still run.
 */
class VpcNetworks(
    private val vpcService: VpcService,
    private val eventBus: EventBus,
) {
    /** The network resources of [vpcId], found by VPC membership. */
    fun discover(vpcId: VpcId): VpcNetworkResources =
        VpcNetworkResources(
            vpcId = vpcId,
            vpcName = vpcService.getVpcName(vpcId),
            securityGroupIds = vpcService.findSecurityGroupsInVpc(vpcId),
            subnetIds = vpcService.findSubnetsInVpc(vpcId),
            internetGatewayId = vpcService.findInternetGatewayByVpc(vpcId),
            routeTableIds = vpcService.findRouteTablesInVpc(vpcId),
        )

    /** Removes [resources], adding one entry to [errors] for each step that fails. */
    fun teardown(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        waitForEniCleanup(resources, errors)
        if (resources.deleteAvailableEnis) deleteAvailableEnis(resources, errors)
        revokeAllSecurityGroupRules(resources, errors)
        deleteSecurityGroups(resources, errors)
        deleteRouteTables(resources, errors)
        deleteSubnets(resources, errors)
        deleteInternetGateway(resources, errors)
        if (resources.ownsVpc) deleteVpc(resources, errors)
    }

    private fun waitForEniCleanup(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        guardedTeardownStep {
            if (resources.ownsVpc) {
                vpcService.waitForNetworkInterfacesCleared(resources.vpcId)
            } else {
                // Other clusters' interfaces share the VPC; only this cluster's subnets must drain.
                vpcService.waitForNetworkInterfacesClearedInSubnets(resources.subnetIds)
            }
        }.onFailure {
            // The teardown goes on after an ENI timeout; the error is recorded.
            errors.add(teardownError("Timeout waiting for network interfaces to clear in VPC ${resources.vpcId}", it))
            eventBus.emit(Event.Infra.NetworkInterfacesStillActive)
        }
    }

    private fun deleteAvailableEnis(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        guardedTeardownStep { vpcService.deleteAvailableNetworkInterfaces(resources.vpcId) }
            .onFailure { errors.add(teardownError("Failed to delete available network interfaces in VPC ${resources.vpcId}", it)) }
    }

    private fun revokeAllSecurityGroupRules(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        if (resources.securityGroupIds.isEmpty()) return

        eventBus.emit(Event.Infra.SecurityGroupRulesRevoking(resources.securityGroupIds.size))

        resources.securityGroupIds.forEach { sgId ->
            guardedTeardownStep {
                vpcService.revokeSecurityGroupRules(sgId)
            }.onFailure { errors.add(teardownError("Failed to revoke rules from security group $sgId", it)) }
        }
    }

    private fun deleteSecurityGroups(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        resources.securityGroupIds.forEach { sgId ->
            guardedTeardownStep { vpcService.deleteSecurityGroup(sgId) }
                .onFailure { errors.add(teardownError("Failed to delete security group $sgId", it)) }
        }
    }

    private fun deleteRouteTables(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        resources.routeTableIds.forEach { rtId ->
            guardedTeardownStep { vpcService.deleteRouteTable(rtId) }
                .onFailure { errors.add(teardownError("Failed to delete route table $rtId", it)) }
        }
    }

    private fun deleteSubnets(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        resources.subnetIds.forEach { subnetId ->
            guardedTeardownStep { vpcService.deleteSubnet(subnetId) }
                .onFailure { errors.add(teardownError("Failed to delete subnet $subnetId", it)) }
        }
    }

    private fun deleteInternetGateway(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        resources.internetGatewayId?.let { igwId ->
            guardedTeardownStep {
                // A kept VPC keeps its main route table, which still routes to this gateway.
                if (!resources.ownsVpc) vpcService.deleteRoutesToInternetGateway(resources.vpcId, igwId)
                vpcService.detachInternetGateway(igwId, resources.vpcId)
                vpcService.deleteInternetGateway(igwId)
            }.onFailure { errors.add(teardownError("Failed to delete internet gateway $igwId", it)) }
        }
    }

    private fun deleteVpc(
        resources: VpcNetworkResources,
        errors: MutableList<String>,
    ) {
        guardedTeardownStep {
            vpcService.deleteVpc(resources.vpcId)
            eventBus.emit(Event.Infra.VpcDeleted(resources.vpcId))
        }.onFailure { errors.add(teardownError("Failed to delete VPC ${resources.vpcId}", it)) }
    }
}

/**
 * Runs one teardown step and turns the failures a step can really throw into a failed [Result]:
 * an AWS SDK error ([SdkException]), a poll that ran out of time ([AwsTimeoutException]) and a
 * waiter that gave up through `error()` ([IllegalStateException]).  Anything else is a defect
 * and propagates.
 */
fun <T> guardedTeardownStep(step: () -> T): Result<T> =
    try {
        Result.success(step())
    } catch (e: SdkException) {
        Result.failure(e)
    } catch (e: AwsTimeoutException) {
        Result.failure(e)
    } catch (e: IllegalStateException) {
        Result.failure(e)
    }

/** Logs a failed teardown step and returns its `TeardownResult` error line, "[message]: cause". */
fun teardownError(
    message: String,
    e: Throwable,
): String {
    val error = "$message: ${e.message}"
    log.error(e) { error }
    return error
}
