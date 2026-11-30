package com.rustyrazorblade.easydblab.kernel.fixtures

import com.rustyrazorblade.easydblab.exceptions.ConfigurationException
import com.rustyrazorblade.easydblab.services.K8sService

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in the kernel that depends on a service and on the exceptions package. It sits under `kernel` so the
 * kernel-layer rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class KernelUsesUpperLayers(
    private val k8sService: K8sService,
) {
    fun fail(): Nothing = throw ConfigurationException("the kernel must not throw this; $k8sService")
}
