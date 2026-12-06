package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService

/**
 * Runs one shell command on every node of a list at once, through [HostOperationsService]'s
 * bounded fan-out, and reports each node's outcome. The kit steps that act on each node
 * (`platform-pvs`, `platform-pvs-delete`) use it, so a step over 100 nodes does not take 100
 * sequential SSH round trips.
 *
 * @param remoteOps runs the command on a node
 * @param hostOperations bounds how many nodes run at once
 */
class NodeCommandFanOut(
    private val remoteOps: RemoteOperationsService,
    private val hostOperations: HostOperationsService,
) {
    /**
     * Runs [command] on every host in [hosts]; every host runs whatever happens on the others.
     *
     * @return each host's alias and outcome, in host order
     */
    fun run(
        hosts: List<ClusterHost>,
        command: String,
    ): List<Pair<String, Result<Unit>>> =
        hostOperations
            .collectFromHosts(hosts, parallel = true) { host ->
                remoteOps.executeRemotely(host = host.toHost(), command = command)
            }.map { it.host.alias to it.result.map { } }
}
