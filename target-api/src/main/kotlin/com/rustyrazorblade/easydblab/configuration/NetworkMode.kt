package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.common.Constants
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How this machine reaches the cluster: the one value that decides whether the SOCKS tunnel is used.
 *
 * `init` records it in `state.json` (`networkMode`), and the CLI copies it into the workspace's proxy
 * env file (`EDL_NETWORK_MODE`) for the tool wrappers and `env.sh`. Both places use the same wire
 * [id], so one name means one thing everywhere. One value with three cases cannot express a
 * combination that means nothing, as two independent flags (Tailscale on, direct on) could.
 *
 * The name says how the cluster is reached, not which cloud runs it, so a later execution
 * environment (K3s in Docker, an existing cluster) records [Direct] without a provider type.
 *
 * Each entry's wire [id] is its [SerialName], given once, so the value `state.json` holds and the
 * value [fromId] accepts cannot differ. [ClusterStateManager.load] checks the recorded value first
 * and fails with a message that names the file and the known values.
 */
@Serializable
enum class NetworkMode {
    /** Through the SOCKS tunnel the CLI manages. */
    @SerialName(Constants.Proxy.NETWORK_MODE_SOCKS)
    Socks,

    /** Over the tailnet, to the cluster's private addresses. */
    @SerialName(Constants.Proxy.NETWORK_MODE_TAILSCALE)
    Tailscale,

    /** The cluster API is reachable from this machine as it is, with no tunnel. */
    @SerialName(Constants.Proxy.NETWORK_MODE_DIRECT)
    Direct,
    ;

    /** The value written to `state.json` and the env file: this entry's [SerialName]. */
    val id: String get() = serializer().descriptor.getElementName(ordinal)

    /** True only in [Socks] mode: every other mode connects directly and never starts the tunnel. */
    val needsTunnel: Boolean get() = this == Socks

    companion object {
        /** The mode whose wire id is [id]; null when [id] is not one. */
        fun fromId(id: String): NetworkMode? = entries.firstOrNull { it.id == id }

        /** The known wire ids, in declaration order, for error messages. */
        val knownIds: String get() = entries.joinToString(", ") { it.id }
    }
}
