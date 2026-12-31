package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.commands.Down
import com.rustyrazorblade.easydblab.commands.Init

/**
 * One option that only a destination whose nodes are VMs can use, and how to tell the user gave it.
 *
 * @property label the option as the user types it
 * @property given whether the command's parsed options use it
 */
class VmOnlyOption<C>(
    val label: String,
    val given: (C) -> Boolean,
)

/**
 * The options `init` and `down` refuse on a managed destination, such as EKS, where the provider
 * runs the nodes: no stress nodes, no VPC easy-db-lab chooses, no AMI, no EMR or OpenSearch, no
 * tailnet. One table, so the refusal and its tests read the same rows.
 *
 * #1304's `initMixins` replaces the `init` rows: each target then declares the options it takes.
 */
object VmOnlyOptions {
    /** The `init` options a managed destination refuses. */
    val INIT: List<VmOnlyOption<Init>> =
        listOf(
            VmOnlyOption("--app") { it.resolvedAppCount > 0 },
            VmOnlyOption("--vpc") { it.existingVpcId != null },
            VmOnlyOption("--ami") { it.ami.isNotBlank() },
            VmOnlyOption("--cidr") { it.cidr != null },
            VmOnlyOption("--spark.enable") { it.spark.enable },
            VmOnlyOption("--opensearch.enable") { it.opensearch.enable },
            VmOnlyOption("--no-tailscale") { it.noTailscale },
        )

    /** The `down` options a managed destination refuses. */
    val DOWN: List<VmOnlyOption<Down>> =
        listOf(
            VmOnlyOption("--all") { it.teardownAll },
            VmOnlyOption("--packer") { it.teardownPacker },
            VmOnlyOption("VPC id") { it.vpcId != null },
        )
}

/** The labels of the options in this table that [command] was given, in table order. */
fun <C> List<VmOnlyOption<C>>.givenIn(command: C): List<String> = filter { it.given(command) }.map { it.label }
