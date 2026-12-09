package com.rustyrazorblade.easydblab.architecture.fixtures

import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.TargetBranchingTest]: a class
 * outside the target modules that branches on a target's location and on its init settings. The test
 * imports it alone to prove the rule fails on it.
 */
class BranchesOnTargetVariant {
    /** The region of an AWS location, found by a `when` on the location's class. */
    fun regionOf(location: Location): String? =
        when (location) {
            is AwsLocation -> location.region
            else -> null
        }

    /** Whether the init settings are AWS ones. */
    fun isAws(settings: TargetInitConfig): Boolean = settings is AwsInitConfig
}
