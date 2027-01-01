package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ServerType

/**
 * The check `cassandra start` and `cassandra restart` run before they touch any node: every
 * targeted db node has a version and that version's JDK recorded.
 *
 * A node only gets a version once `cassandra use <version>` has run against it, which both
 * records the version in cluster state and points `/usr/local/cassandra/current` at that install
 * on the box. Starting a node without one produces a confusing systemd failure far downstream, so
 * the command is refused up front with an actionable message.
 */
class CassandraVersionCheck(
    private val hostOperationsService: HostOperationsService,
) {
    /**
     * Throws, naming the nodes and `cassandra use`, when a db node that [hostList] selects (every
     * one when it is blank) has no version or no JDK recorded in [state]. [verb] ends the message:
     * "before [verb]."
     */
    fun requireAssigned(
        state: ClusterState,
        hostList: String,
        verb: String,
    ) {
        val targets =
            hostOperationsService
                .filteredHosts(state.hosts, ServerType.Database, hostList)
                .map { it.alias }
        val missing = targets.filter { state.nodes[it]?.version.isNullOrBlank() }
        check(missing.isEmpty()) {
            "No version assigned for node(s): ${missing.joinToString(", ")}. " +
                "Run 'cassandra use <version>' (e.g. 'cassandra use 5.0') to assign a version before $verb."
        }
        val noJdk = targets.filter { state.nodes[it]?.javaVersion.isNullOrBlank() }
        check(noJdk.isEmpty()) {
            "No JDK recorded for the active version of node(s): ${noJdk.joinToString(", ")}. " +
                "Run 'cassandra use <version>' on them to record it before $verb."
        }
    }
}
