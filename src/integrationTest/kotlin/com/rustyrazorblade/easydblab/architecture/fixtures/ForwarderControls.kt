package com.rustyrazorblade.easydblab.architecture.fixtures

import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.NoHostPortForwarderTest]: it
 * starts the sshd forwarder through `Testcontainers.exposeHostPorts`. The test imports it alone to
 * prove the rule fails on it; nothing calls it.
 */
class ExposesHostPorts {
    fun expose() {
        Testcontainers.exposeHostPorts(CONTROL_PORT)
    }

    private companion object {
        const val CONTROL_PORT = 4566
    }
}

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.NoHostPortForwarderTest]: it
 * starts the sshd forwarder through a container's `withAccessToHost`. The test imports it alone to
 * prove the rule fails on it; nothing calls it.
 */
class GivesContainerHostAccess {
    fun open(container: GenericContainer<*>) {
        container.withAccessToHost(true)
    }
}
