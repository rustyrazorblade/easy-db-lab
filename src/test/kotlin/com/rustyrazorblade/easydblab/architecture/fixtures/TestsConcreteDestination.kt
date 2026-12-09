package com.rustyrazorblade.easydblab.architecture.fixtures

import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.TargetBranchingTest]: a class
 * outside the target modules that tests a profile's destination against a concrete destination class.
 * The test imports it alone to prove the rule fails on it.
 */
class TestsConcreteDestination {
    /** Whether the destination is an AWS one. */
    fun isAws(destination: Destination): Boolean = destination is AwsDestination
}
