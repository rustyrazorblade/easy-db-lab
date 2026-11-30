package com.rustyrazorblade.easydblab.proxy.fixtures

import com.rustyrazorblade.easydblab.services.K8sService

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in the proxy package that depends on a service. It sits under `proxy` so the proxy-layer rule applies
 * to it; the test imports it alone to prove the rule fails on it.
 */
class ProxyUsesServices(
    val k8sService: K8sService,
)
