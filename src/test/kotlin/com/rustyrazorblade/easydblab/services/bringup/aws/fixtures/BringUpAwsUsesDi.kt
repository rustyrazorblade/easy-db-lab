package com.rustyrazorblade.easydblab.services.bringup.aws.fixtures

import com.rustyrazorblade.easydblab.di.KoinModules

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in the EC2 bring-up adapter package that depends on the wiring layer. The test imports it alone to
 * prove the rule fails on it.
 */
class BringUpAwsUsesDi(
    val modules: KoinModules,
)
