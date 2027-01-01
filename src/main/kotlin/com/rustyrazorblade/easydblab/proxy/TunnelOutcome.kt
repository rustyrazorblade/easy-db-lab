package com.rustyrazorblade.easydblab.proxy

/** What the tunnel preflight found for the command that runs now ([ProxyPreflight]). */
sealed interface TunnelOutcome {
    /** The preflight started or reused [state] for this command. */
    data class Obtained(
        val state: SocksProxyState,
    ) : TunnelOutcome

    /** The tunnel failed to establish, and the command tolerates it (`@RequiresProxy(tolerateFailure = true)`). */
    data class Failed(
        val cause: Throwable,
    ) : TunnelOutcome

    /** No tunnel for this command: it has no `@RequiresProxy`, the workspace has no cluster, or the cluster needs none. */
    data object NotNeeded : TunnelOutcome
}
