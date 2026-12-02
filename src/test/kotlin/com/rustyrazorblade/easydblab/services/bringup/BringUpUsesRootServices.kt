package com.rustyrazorblade.easydblab.services.bringup

import com.rustyrazorblade.easydblab.services.ExternalIpService

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `services.bringup` that depends on a class in the `services` package itself. The test imports it
 * alone to prove the bring-up rule fails on it.
 */
class BringUpUsesRootServices(
    val externalIp: ExternalIpService,
)
