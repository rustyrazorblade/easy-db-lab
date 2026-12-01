package com.rustyrazorblade.easydblab.services.fixtures

import com.rustyrazorblade.easydblab.server.ClusterStatusCollector

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `services` that depends on the `server` package. It sits under `services` so the
 * services-to-server rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class ServicesUseServer(
    val collector: ClusterStatusCollector,
)
