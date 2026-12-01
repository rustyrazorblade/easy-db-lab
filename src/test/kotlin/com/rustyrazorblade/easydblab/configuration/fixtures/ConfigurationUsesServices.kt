package com.rustyrazorblade.easydblab.configuration.fixtures

import com.rustyrazorblade.easydblab.services.K8sService

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `configuration` that depends on the `services` package. It sits under `configuration` so the
 * configuration-to-services rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class ConfigurationUsesServices(
    val k8sService: K8sService,
)
