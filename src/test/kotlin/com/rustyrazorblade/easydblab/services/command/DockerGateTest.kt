package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.RequireDocker
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.docker.DockerClientInterface
import com.rustyrazorblade.easydblab.providers.docker.DockerClientProvider
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

/** [DockerGate] ends the process with exit code 1 when Docker does not answer a health check. */
class DockerGateTest {
    @RequireDocker
    private class DockerMarked

    private val eventBus = EventBus()
    private val events = recordEvents(eventBus)
    private val annotations = DockerMarked::class.annotations

    private fun provider(client: () -> DockerClientInterface): DockerClientProvider =
        object : DockerClientProvider {
            override fun getDockerClient(): DockerClientInterface = client()
        }

    /** Controls: drop the setup instruction (the exact list fails); exit 0 (the code assertion fails). */
    @Test
    fun `an unreachable docker emits exactly DockerNotAvailable then the setup instruction, and exits 1`() {
        val gate = DockerGate(provider { error("docker is not running") }, eventBus, throwingExit)

        assertThatThrownBy { gate.check(callFor(annotations)) }
            .isInstanceOfSatisfying(ExitCalled::class.java) { assertThat(it.code).isEqualTo(1) }

        assertThat(events).containsExactly(
            Event.Command.DockerNotAvailable,
            Event.Command.DockerSetupInstruction("Please ensure Docker is installed and running before executing this command."),
        )
    }

    /** Control: treat every check as failed; the gate then exits. */
    @Test
    fun `a reachable docker passes`() {
        val client = mock<DockerClientInterface>()
        val gate = DockerGate(provider { client }, eventBus, throwingExit)

        assertThat(gate.check(callFor(annotations))).isNull()
        assertThat(events).isEmpty()
    }

    @Test
    fun `applies is false without the annotation`() {
        val gate = DockerGate(provider { error("unused") }, eventBus, throwingExit)

        assertThat(gate.applies(emptyList())).isFalse()
        assertThat(gate.applies(annotations)).isTrue()
    }
}
