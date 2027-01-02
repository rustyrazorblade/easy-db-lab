package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException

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
    private val eventBus: EventBus,
) {
    /**
     * Refuses the command when a db node that [hostList] selects (every one when it is blank) has
     * no version or no JDK recorded in [state]. It emits [Event.Cassandra.VersionNotAssigned] or
     * [Event.Cassandra.JdkNotRecorded], which name the nodes, `cassandra use` and [verb], then
     * throws a [CommandFailedException], so the CLI prints the refusal once with no class name.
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
        if (missing.isNotEmpty()) refuse(Event.Cassandra.VersionNotAssigned(missing, verb))
        val noJdk = targets.filter { state.nodes[it]?.javaVersion.isNullOrBlank() }
        if (noJdk.isNotEmpty()) refuse(Event.Cassandra.JdkNotRecorded(noJdk, verb))
    }

    private fun refuse(event: Event.Cassandra): Nothing {
        eventBus.emit(event)
        throw CommandFailedException(event.toDisplayString())
    }
}
