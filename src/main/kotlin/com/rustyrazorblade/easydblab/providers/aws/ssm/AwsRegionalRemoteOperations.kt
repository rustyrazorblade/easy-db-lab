package com.rustyrazorblade.easydblab.providers.aws.ssm

import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.providers.ssh.RegionalRemoteOperations
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.providers.ssh.SSHConnectionProvider
import com.rustyrazorblade.easydblab.providers.ssh.SshRoute

/**
 * Remote operations for a profile on [transport] in [profileRegion]. [SshTransport.Direct] reaches
 * every region over the [shared] route; [SshTransport.Ssm] reaches only the profile region that way,
 * because a Session Manager session reaches only instances in its own region, and any other region
 * over a new route from [ssmRouteFor].
 */
fun regionalRemoteOperationsFor(
    shared: RemoteOperationsService,
    transport: SshTransport,
    profileRegion: String,
    ssmRouteFor: (region: String) -> SshRoute,
    connectionsOver: (SshRoute) -> SSHConnectionProvider,
): RegionalRemoteOperations =
    RegionalRemoteOperations(
        shared = shared,
        regionalRoute = { region ->
            when {
                transport == SshTransport.Direct || region == profileRegion -> null
                else -> ssmRouteFor(region)
            }
        },
        connectionsOver = connectionsOver,
    )
