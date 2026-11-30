package com.rustyrazorblade.easydblab.providers.ssh

import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.proxy.ProxyConstants
import java.time.Duration

/** The address and port the in-process SSH client dials to reach a host's sshd. */
data class SshEndpoint(
    val address: String,
    val port: Int,
)

/**
 * How this machine reaches a cluster node's sshd: one implementation per SSH transport.
 *
 * Both SSH clients take their route from here, so the transport is decided once, in Koin, rather
 * than separately by each client. The in-process client dials [endpoint]. The OpenSSH paths (the
 * SOCKS tunnel and the `env.sh` helpers) use the generated `sshConfig`, which carries
 * [proxyCommand] for each host.
 */
interface SshRoute : AutoCloseable {
    /** Where the in-process client connects for [host]. */
    fun endpoint(host: Host): SshEndpoint

    /** The ssh_config `ProxyCommand` for [host], or null when ssh should dial the host's `Hostname` itself. */
    fun proxyCommand(host: Host): String?

    /** How many times, 500ms apart, a fresh OpenSSH SOCKS tunnel over this route is probed before it counts as failed. */
    val tunnelVerifyAttempts: Int

    /**
     * The sentence a SOCKS tunnel failure adds when ssh over this route never connected, naming the
     * likely cause; null when the route has none to name. [sshOpenToAll] is whether the cluster's
     * security group admits SSH from every address (`init --open`).
     */
    fun tunnelConnectFailureHint(sshOpenToAll: Boolean): String? = null

    /**
     * How long the in-process client waits for key exchange and authentication over this route,
     * or null for MINA's own default (120s).
     */
    val authTimeout: Duration?
        get() = null

    /**
     * Reports that a connection to [host] through [endpoint] failed, so the next [endpoint] call
     * must not hand out the same path. A route that started something to reach the host stops it;
     * a route with nothing to retire does nothing.
     */
    fun invalidate(host: Host) = Unit

    /** Releases anything the route started to make hosts reachable. */
    override fun close() = Unit
}

/**
 * The `direct` transport: dial the node's public IP. Nothing is started, so there is nothing to
 * close or invalidate.
 */
class DirectSshRoute(
    private val sshPort: Int,
) : SshRoute {
    override fun endpoint(host: Host): SshEndpoint = SshEndpoint(host.public, sshPort)

    override fun proxyCommand(host: Host): String? = null

    override val tunnelVerifyAttempts: Int = ProxyConstants.DIRECT_TUNNEL_VERIFY_ATTEMPTS

    /**
     * ssh dials the node's port 22 from this machine. Unless the cluster is open, the security group
     * admits that only from the IPs it lists: the one `up` detected, and any `ingress allow` added.
     */
    override fun tunnelConnectFailureHint(sshOpenToAll: Boolean): String? =
        when {
            sshOpenToAll -> null
            else ->
                "The cluster's security group allows SSH only from the IPs it lists, " +
                    "so a changed public IP is the likely cause. " +
                    "Run `easy-db-lab ingress allow` to add this machine's current public IP."
        }
}
