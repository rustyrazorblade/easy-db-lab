package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.RequireDocker
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.docker.DockerClientProvider
import io.github.oshai.kotlinlogging.KotlinLogging

/** Ends the process with exit code 1 before a [RequireDocker] command when Docker does not answer. */
class DockerGate(
    private val dockerClientProvider: DockerClientProvider,
    private val eventBus: EventBus,
    private val processExit: ProcessExit,
) : CommandGate {
    override fun applies(annotations: List<Annotation>): Boolean = annotations.any { it is RequireDocker }

    override fun check(call: GateCall): Int? {
        if (!checkDockerAvailability()) {
            eventBus.emit(Event.Command.DockerNotAvailable)
            eventBus.emit(
                Event.Command.DockerSetupInstruction(
                    "Please ensure Docker is installed and running before executing this command.",
                ),
            )
            processExit.exit(Constants.ExitCodes.ERROR)
        }
        return null
    }

    private fun checkDockerAvailability(): Boolean =
        runCatchingException {
            val dockerClient = dockerClientProvider.getDockerClient()
            // Try to list images as a simple health check
            dockerClient.listImages("", "")
        }.onFailure { e -> log.error(e) { "Docker availability check failed" } }.isSuccess

    companion object {
        private val log = KotlinLogging.logger {}
    }
}
