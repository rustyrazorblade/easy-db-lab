package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.services.aws.EC2InstanceService
import com.rustyrazorblade.easydblab.services.aws.LaunchCapacityPreflight
import com.rustyrazorblade.easydblab.services.bringup.aws.Ec2BringUpPorts
import com.rustyrazorblade.easydblab.services.bringup.aws.Ec2InstanceStateWatcher
import com.rustyrazorblade.easydblab.services.bringup.k3s.K3sBringUpSteps
import org.koin.dsl.module

/**
 * Wires the one place that joins a provider's bring-up ports to the cluster software's steps.
 * `services` cannot hold it, because the join names both the EC2 adapter package and the K3s one,
 * and a `services` -> `di` edge would close a cycle with `KoinModules`.
 */
val bringUpModule =
    module {
        factory<Ec2BringUpPorts> {
            val ec2 = get<EC2InstanceService>()
            Ec2K3sBringUp(ec2, get<LaunchCapacityPreflight>(), { Ec2InstanceStateWatcher(ec2) }, get<K3sBringUpSteps>())
        }
    }
