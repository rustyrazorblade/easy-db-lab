package com.rustyrazorblade.easydblab.providers.ssh

import org.koin.dsl.module

/**
 * Koin module for SSH-related dependency injection.
 *
 * Provides:
 * - SSHConnectionProvider as a singleton (manages connection pool)
 * - RemoteOperationsService as a factory (stateless operations)
 * - RegionalRemoteOperations as a factory, over the destination's [RegionRoutes]
 *
 * Note: SSHConfiguration must be provided by another module (e.g., contextModule). The one
 * [SshRoute] and the [RegionRoutes] are bound by the destination's module (`AwsClientsModule` for
 * AWS), which is the only place that knows the transport the profile chose.
 */
val sshModule =
    module {
        // SSH connection provider - singleton because it manages a connection pool
        single<SSHConnectionProvider> { DefaultSSHConnectionProvider(get(), get()) }

        // Remote operations service - factory because it's stateless
        factory<RemoteOperationsService> { DefaultRemoteOperationsService(get()) }

        // Remote operations for hosts in another region (an AMI build's own): the shared service where
        // the shared route reaches the region, else connections of the region's own over its route.
        factory {
            val routes = get<RegionRoutes>()
            val config = get<SSHConfiguration>()
            RegionalRemoteOperations(
                shared = get(),
                regionalRoute = routes::ownRouteFor,
                connectionsOver = { route -> DefaultSSHConnectionProvider(config, route) },
            )
        }
    }
