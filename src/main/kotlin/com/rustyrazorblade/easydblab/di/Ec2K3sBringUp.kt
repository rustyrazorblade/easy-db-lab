package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.services.aws.EC2InstanceService
import com.rustyrazorblade.easydblab.services.aws.LaunchCapacityPreflight
import com.rustyrazorblade.easydblab.services.bringup.BringUpPortSet
import com.rustyrazorblade.easydblab.services.bringup.InstanceTracker
import com.rustyrazorblade.easydblab.services.bringup.aws.Ec2BringUpPorts
import com.rustyrazorblade.easydblab.services.bringup.aws.Ec2BringUpRequest
import com.rustyrazorblade.easydblab.services.bringup.aws.Ec2InstanceFleet
import com.rustyrazorblade.easydblab.services.bringup.k3s.K3sBringUpSteps

/**
 * The ports of a bring-up on EC2 with K3s (design D12): a new [InstanceTracker] from [tracker] for
 * each run, [Ec2InstanceFleet] for replacements, and the K3s steps. It is the one place the
 * provider and the cluster software meet, so it lives in `di`, the wiring layer: neither the EC2
 * adapter package nor the K3s one names the other. A second provider builds its own.
 */
class Ec2K3sBringUp(
    private val ec2: EC2InstanceService,
    private val preflight: LaunchCapacityPreflight,
    private val tracker: () -> InstanceTracker,
    private val steps: K3sBringUpSteps,
) : Ec2BringUpPorts {
    override fun ports(request: Ec2BringUpRequest): BringUpPortSet =
        BringUpPortSet(
            tracker = tracker(),
            fleet = Ec2InstanceFleet(ec2, preflight, request.launches, request.plan),
            nodeSteps = steps.nodeSteps(request.state),
            controlSteps = steps.controlSteps(request.route, request.state, request.workspace),
            state = request.state,
        )
}
