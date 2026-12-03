package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterHost

/**
 * The hosts of one node pool that get a kit's local PVs, and the ordinal of each PV.
 *
 * A PV is pinned to the node whose ordinal label matches its own, and that label is the number in
 * the host's alias. The ordinal therefore comes from the alias, not from the host's list position,
 * so a lost or added host never moves another host's PV.
 *
 * @property hosts The hosts that get a PV and a data directory
 * @property ordinals The ordinal of each PV, in the order of [hosts]
 */
data class PlatformPvTargets(
    val hosts: List<ClusterHost>,
    val ordinals: List<Int>,
) {
    /** The number of PVs. */
    val size: Int get() = ordinals.size

    companion object {
        /**
         * Selects the targets in [poolHosts]. A blank [hostFilter] selects every host; otherwise it is a
         * comma-separated list of aliases, and only those hosts are selected.
         *
         * @throws IllegalStateException if [hostFilter] names a host that is not in [poolHosts].
         */
        fun select(
            poolHosts: List<ClusterHost>,
            hostFilter: String,
        ): PlatformPvTargets {
            val ordinals = poolHosts.mapIndexed { index, host -> host.alias to (host.ordinal() ?: index) }.toMap()
            val wanted = hostFilter.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val unknown = wanted.filterNot { it in ordinals }
            check(unknown.isEmpty()) {
                "No host ${unknown.joinToString(", ")} in this node pool (${ordinals.keys.joinToString(", ")})"
            }
            val selected = if (wanted.isEmpty()) poolHosts else poolHosts.filter { it.alias in wanted }
            return PlatformPvTargets(selected, selected.map { ordinals.getValue(it.alias) })
        }
    }
}
