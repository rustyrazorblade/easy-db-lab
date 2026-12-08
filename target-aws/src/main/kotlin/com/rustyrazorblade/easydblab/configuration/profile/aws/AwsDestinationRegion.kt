package com.rustyrazorblade.easydblab.configuration.profile.aws

import com.rustyrazorblade.easydblab.configuration.profile.DestinationRegion

/**
 * The AWS adapter of [DestinationRegion]: the region of the profile's AWS destination, read from
 * [destination] at each call so a region saved later in the process is the one returned.
 */
class AwsDestinationRegion(
    private val destination: AwsDestinationAccess,
) : DestinationRegion {
    override fun current(): String = destination.current().location.region
}
