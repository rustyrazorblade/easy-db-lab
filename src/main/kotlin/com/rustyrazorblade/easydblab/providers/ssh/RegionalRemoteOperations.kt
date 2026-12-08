package com.rustyrazorblade.easydblab.providers.ssh

import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.ssh.ISSHClient

/**
 * Remote operations that reach hosts in a region named at call time.
 *
 * The shared [RemoteOperationsService] reaches hosts over the profile's [SshRoute]. A transport
 * that dials the host's address reaches any region that way, but one that goes through a regional
 * API (SSM Session Manager) reaches only instances in the region its route was built for. An AMI
 * build in another region (`--region`) therefore gets SSH connections of its own, over a route for
 * that region, which [RegionRemote.close] stops.
 *
 * The destination's Koin module decides which regions the shared route cannot reach, as a
 * [RegionRoutes]; `SSHModule` builds this over it, so this class names no transport.
 *
 * @param shared the shared service
 * @param regionalRoute a new route for a region the shared route cannot reach, or null when it can
 * @param connectionsOver new SSH connections over a route
 */
class RegionalRemoteOperations(
    private val shared: RemoteOperationsService,
    private val regionalRoute: (region: String) -> SshRoute?,
    private val connectionsOver: (SshRoute) -> SSHConnectionProvider,
) {
    /** Remote operations for hosts in [region]; the caller closes it. */
    fun forRegion(region: String): RegionRemote =
        regionalRoute(region)?.let { route -> RegionRemote.Own(route, connectionsOver) } ?: RegionRemote.Shared(shared)
}

/** Remote operations bound to one region, and whatever was opened to reach it. */
sealed interface RegionRemote : AutoCloseable {
    /** Runs commands on hosts in the region. */
    val operations: RemoteOperationsService

    /** The shared service, which reaches this region already; closing leaves it open. */
    class Shared(
        override val operations: RemoteOperationsService,
    ) : RegionRemote {
        override fun close() = Unit
    }

    /**
     * Connections of this region's own over [route], opened on the first connection [operations]
     * asks for, so a build that never reaches its builder opens no SSH client. Closing stops them,
     * which closes the route; a route no connection was opened over is closed directly.
     */
    class Own(
        private val route: SshRoute,
        connectionsOver: (SshRoute) -> SSHConnectionProvider,
    ) : RegionRemote {
        private val connections = OnFirstConnection { connectionsOver(route) }

        override val operations: RemoteOperationsService = DefaultRemoteOperationsService(connections)

        override fun close() {
            when {
                connections.opened -> connections.stop()
                else -> route.close()
            }
        }
    }

    /** Creates the real connections through [open] when the first connection is asked for. */
    private class OnFirstConnection(
        open: () -> SSHConnectionProvider,
    ) : SSHConnectionProvider {
        private val real = lazy(open)

        val opened: Boolean get() = real.isInitialized()

        override fun getConnection(host: Host): ISSHClient = real.value.getConnection(host)

        override fun discard(host: Host) {
            if (opened) real.value.discard(host)
        }

        override fun stop() {
            if (opened) real.value.stop()
        }
    }
}
