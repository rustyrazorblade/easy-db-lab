package com.rustyrazorblade.easydblab.configuration.profile

/**
 * The region of the profile's destination, read at the moment it is needed.
 *
 * Neutral code that only needs where the destination is (the template variables' fallback region
 * when a cluster state records none) asks this, so it names no provider's destination type. Each
 * destination supplies its own adapter; AWS's is `profile/aws/AwsDestinationRegion`.
 */
fun interface DestinationRegion {
    /** The destination's region as the profile saves it now, such as `us-west-2`. */
    fun current(): String
}
