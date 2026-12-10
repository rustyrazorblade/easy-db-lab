package com.rustyrazorblade.easydblab.containers.fixtures

import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.providers.docker.Docker
import com.rustyrazorblade.easydblab.services.K8sService

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `containers` that depends on a command, a service and a provider. It sits under `containers` so
 * the containers rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class ContainersUseUpperLayers(
    val command: PicoBaseCommand,
    val k8sService: K8sService,
    val docker: Docker,
)
