package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import java.io.File

/**
 * What the command executor does for a `@RequiresProxy` command before it runs: start or reuse the
 * SOCKS tunnel when the cluster is provisioned, its infrastructure is UP, and its network mode is
 * `socks`.
 *
 * Whenever the workspace has a cluster state, it also writes the wrappers and records the cluster's
 * network mode in the proxy env file, through [WorkspaceShellTools]. A cluster in `tailscale` or
 * `direct` mode never starts a tunnel, so without this the tool wrappers and `env.sh` would have no
 * record of how to reach the cluster. A tunnel recorded earlier is left recorded and running when
 * the mode says no tunnel is needed: the wrappers ignore it, and `socks stop` and `down` stop it.
 *
 * A failure to establish the tunnel propagates: the annotation says the command cannot work without it.
 *
 * What it found is recorded for the command about to run, as one [TunnelOutcome]:
 * - [tunnelForCommand] is the tunnel it started or reused, so a command that reports the tunnel
 *   (`up`) says what happened in this invocation. Asking the service again would find the tunnel
 *   the preflight just started and call it "already running".
 * - [failure] is the failure the executor recorded ([recordFailure]) for a command that tolerates
 *   one (`status`), so the command can report a degraded state.
 *
 * The record is per thread, so a stale outcome from one command never reaches the next command that
 * a `Server` or `Repl` session runs on the same thread. The executor clears it before every command.
 */
class ProxyPreflight(
    private val clusterStateManager: ClusterStateManager,
    private val socksProxyService: SocksProxyService,
    private val workspaceShellTools: WorkspaceShellTools,
    private val workspace: File,
) {
    // Clearing removes the entry, so an idle thread holds nothing; read it through current().
    private val outcome = ThreadLocal<TunnelOutcome?>()

    /** This thread's outcome; no entry is [TunnelOutcome.NotNeeded]. */
    private fun current(): TunnelOutcome = outcome.get() ?: TunnelOutcome.NotNeeded

    /**
     * The tunnel this thread's last [ensureTunnel] started or reused, with its `reused` flag as the
     * service returned it; null when it obtained none or [clear] has run since.
     */
    fun tunnelForCommand(): SocksProxyState? = (current() as? TunnelOutcome.Obtained)?.state

    /** The failure recorded for this thread's command by [recordFailure]; null when none was, or [clear] has run since. */
    fun failure(): Throwable? = (current() as? TunnelOutcome.Failed)?.cause

    /**
     * Records that the tunnel failed to establish for the command about to run. Only `ProxyGate`'s
     * tolerant branch calls it, for a `@RequiresProxy(tolerateFailure = true)` command.
     */
    fun recordFailure(cause: Throwable) {
        outcome.set(TunnelOutcome.Failed(cause))
    }

    /** Forgets the recorded outcome. The executor calls it before every command. */
    fun clear() {
        outcome.remove()
    }

    /**
     * Starts or reuses the tunnel when the cluster needs one; does nothing in a directory with no cluster.
     *
     * A `state.json` that cannot be loaded fails here, with the load's own message. Several
     * `@RequiresProxy` commands (`stress list`, `kit uninstall`, ...) never load the state themselves,
     * so skipping the tunnel would surface later as a connect timeout that names no cause.
     */
    fun ensureTunnel() {
        outcome.remove()
        if (!clusterStateManager.exists()) return
        val state = clusterStateManager.load()
        workspaceShellTools.prepare(workspace, state)
        if (!state.isInfrastructureUp() || !state.networkMode.needsTunnel) return
        val controlHost = state.getControlHost() ?: return
        outcome.set(TunnelOutcome.Obtained(socksProxyService.ensureRunning(controlHost)))
    }
}
