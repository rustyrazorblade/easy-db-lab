package com.rustyrazorblade.easydblab.architecture.fixtures

import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.aws.AwsTargetPlugin

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.TargetBranchingTest]: a class
 * outside the target modules that builds a concrete plugin instead of asking the registry for a type.
 * The test imports it alone to prove the rule fails on it.
 */
class NamesConcretePlugin {
    /** The AWS plugin, built by name. */
    fun aws(): TargetPlugin = AwsTargetPlugin()
}
