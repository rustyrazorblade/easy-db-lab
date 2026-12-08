package com.rustyrazorblade.easydblab.providers.ssh

/**
 * Which regions the shared [SshRoute] cannot reach, and a route of their own for each.
 *
 * A transport that dials a host's address reaches any region over the shared route, but one that
 * goes through a regional API (SSM Session Manager) reaches only the region its route was built
 * for. The destination's Koin module binds this with its transport's rule; the root module builds
 * the remote operations for a region (`RegionalRemoteOperations`) on top of it, so the rule names
 * no SSH connection type and the SSH code names no transport.
 */
fun interface RegionRoutes {
    /** A new route for hosts in [region], which the caller closes, or null when the shared route reaches them. */
    fun ownRouteFor(region: String): SshRoute?
}
