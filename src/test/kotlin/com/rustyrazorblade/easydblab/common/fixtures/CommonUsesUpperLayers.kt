package com.rustyrazorblade.easydblab.common.fixtures

import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.providers.docker.DockerException
import com.rustyrazorblade.easydblab.proxy.ProxyConstants
import com.rustyrazorblade.easydblab.services.K8sService

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `common` that depends on commands, configuration, providers, services and the proxy. It sits under
 * `common` so the common-layer rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class CommonUsesUpperLayers(
    private val command: PicoBaseCommand,
    private val state: ClusterState,
    private val k8sService: K8sService,
) {
    /** Reads a non-const proxy constant, so the class file holds a real reference to `ProxyConstants`. */
    fun ports(): IntRange = ProxyConstants.LOCAL_PORT_RANGE

    fun fail(): Nothing = throw DockerException("common must not throw this; $command $state $k8sService", IllegalStateException())
}
