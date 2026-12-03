package com.rustyrazorblade.easydblab.providers.ssh

import org.koin.dsl.module

/**
 * Koin module for SSH-related dependency injection.
 *
 * Provides:
 * - SSHConnectionProvider as a singleton (manages connection pool)
 * - RemoteOperationsService as a factory (stateless operations)
 *
 * Note: SSHConfiguration must be provided by another module (e.g., contextModule). The one
 * [SshRoute] and the [RegionalRemoteOperations] are bound by the destination's module
 * (`AwsClientsModule` for AWS), which is the only place that knows the transport the profile chose.
 */
val sshModule =
    module {
        // SSH connection provider - singleton because it manages a connection pool
        single<SSHConnectionProvider> { DefaultSSHConnectionProvider(get(), get()) }

        // Remote operations service - factory because it's stateless
        factory<RemoteOperationsService> { DefaultRemoteOperationsService(get()) }
    }
