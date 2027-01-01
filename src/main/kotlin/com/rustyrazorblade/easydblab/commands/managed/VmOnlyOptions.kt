package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.commands.Down
import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.CniMode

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
 * runs the nodes: no stress nodes, no VPC easy-db-lab chooses, no AMI, no EBS volumes, no CNI
 * choice, no EMR or OpenSearch, no tailnet, and no observability stack yet (#1271 adds it), so no
 * tenant and no telemetry redirect. One table, so the refusal and its tests read the same rows.
 *
 * #1304's `initMixins` replaces the `init` rows: each target then declares the options it takes.
 */
object VmOnlyOptions {
    /** The `init` options a managed destination refuses. */
    val INIT: List<VmOnlyOption<Init>> =
        listOf(
            VmOnlyOption("--app") { it.resolvedAppCount > 0 },
            VmOnlyOption("--app.instance-type") { it.resolvedAppInstanceType != Init.DEFAULT_APP_INSTANCE_TYPE },
            VmOnlyOption("--vpc") { it.existingVpcId != null },
            VmOnlyOption("--ami") { it.ami.isNotBlank() },
            VmOnlyOption("--cidr") { it.cidr != null },
            VmOnlyOption("--cni") { it.cni != CniMode.Cilium },
            VmOnlyOption("--ebs.type") { it.ebsType != "NONE" },
            VmOnlyOption("--ebs.size") { it.ebsSize != Init.DEFAULT_EBS_SIZE_GB },
            VmOnlyOption("--ebs.iops") { it.ebsIops != 0 },
            VmOnlyOption("--ebs.throughput") { it.ebsThroughput != 0 },
            VmOnlyOption("--ebs.optimized") { it.ebsOptimized },
            VmOnlyOption("--spark.enable") { it.spark.enable },
            VmOnlyOption("--opensearch.enable") { it.opensearch.enable },
            VmOnlyOption("--no-tailscale") { it.noTailscale },
            VmOnlyOption("--tenant") { it.tenant != Constants.Observability.DEFAULT_TENANT },
            VmOnlyOption("--redirect-telemetry") { it.redirectTelemetry != null },
            VmOnlyOption("--redirect-metrics-endpoint") { it.redirectMetricsEndpoint != null },
            VmOnlyOption("--redirect-logs-endpoint") { it.redirectLogsEndpoint != null },
            VmOnlyOption("--redirect-traces-endpoint") { it.redirectTracesEndpoint != null },
            VmOnlyOption("--redirect-profiles-endpoint") { it.redirectProfilesEndpoint != null },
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
