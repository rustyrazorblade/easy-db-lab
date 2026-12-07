package com.rustyrazorblade.easydblab.services.bringup.aws

import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.providers.aws.InstanceCreationConfig
import com.rustyrazorblade.easydblab.services.aws.CapacityPlan
import com.rustyrazorblade.easydblab.services.bringup.BringUpPortSet
import com.rustyrazorblade.easydblab.services.bringup.ClusterStateWriter
import com.rustyrazorblade.easydblab.services.bringup.OperatorRoute
import java.io.File

/**
 * What one EC2 bring-up is bound to: `up`'s state [state] writer, the operator's [route], the
 * [workspace], each server type's launch request (a replacement is launched with the same one),
 * and the capacity [plan] a replacement is checked against.
 */
data class Ec2BringUpRequest(
    val state: ClusterStateWriter,
    val route: OperatorRoute,
    val workspace: File,
    val launches: Map<ServerType, InstanceCreationConfig>,
    val plan: CapacityPlan,
)

/** Builds the ports of one bring-up on EC2; `up` holds it, so its tests can bring up over fakes. */
fun interface Ec2BringUpPorts {
    /** The ports for one bring-up bound to [request]. */
    fun ports(request: Ec2BringUpRequest): BringUpPortSet
}
