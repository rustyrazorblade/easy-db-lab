package com.rustyrazorblade.easydblab.providers.aws.ssm

import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.providers.ssh.RegionRoutes
import com.rustyrazorblade.easydblab.providers.ssh.SshRoute

/**
 * The regions a profile on [transport] in [profileRegion] reaches over its shared route.
 * [SshTransport.Direct] reaches every region that way; [SshTransport.Ssm] reaches only the profile
 * region, because a Session Manager session reaches only instances in its own region, and any
 * other region over a new route from [ssmRouteFor].
 */
fun awsRegionRoutes(
    transport: SshTransport,
    profileRegion: String,
    ssmRouteFor: (region: String) -> SshRoute,
): RegionRoutes =
    RegionRoutes { region ->
        when {
            transport == SshTransport.Direct || region == profileRegion -> null
            else -> ssmRouteFor(region)
        }
    }
