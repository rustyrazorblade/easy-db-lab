package com.rustyrazorblade.easydblab.services.bringup.aws.fixtures

import com.rustyrazorblade.easydblab.services.bringup.k3s.K3sBringUpSteps

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in the EC2 bring-up adapter package that depends on the K3s one. The test imports it alone to prove
 * the rule fails on it.
 */
class BringUpAwsUsesK3s(
    val steps: K3sBringUpSteps,
)
