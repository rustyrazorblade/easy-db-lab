package com.rustyrazorblade.easydblab.docker

import com.github.dockerjava.api.command.InspectContainerResponse
import com.github.dockerjava.api.exception.ConflictException
import com.github.dockerjava.api.exception.DockerClientException
import com.github.dockerjava.api.exception.InternalServerErrorException
import com.github.dockerjava.api.exception.NotFoundException
import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.providers.docker.DockerClientInterface
import com.rustyrazorblade.easydblab.providers.docker.DockerException
import com.rustyrazorblade.easydblab.providers.docker.DockerRetry
import io.github.resilience4j.retry.RetryConfig
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.IOException
import java.time.Duration
import java.util.stream.Stream

/**
 * Which Docker API failures [ContainerExecutor] retries. The Docker daemon is an external system,
 * so its client is mocked; the retry policy is the production one with a 1ms backoff.
 *
 * A socket error reaches the executor as the project [DockerException] the client seam
 * (`DefaultDockerClient.dockerTransport`) raises around docker-java's bare
 * RuntimeException(IOException); [socketFailure] builds that shape.
 */
class ContainerExecutorRetryTest : BaseKoinTest() {
    private val client = mock<DockerClientInterface>()
    private val fastRetry: RetryConfig =
        RetryConfig.from<Unit>(DockerRetry.createDockerRetryConfig<Unit>()).intervalFunction { _ -> 1L }.build()

    private val events = mutableListOf<Event>()

    @BeforeEach
    fun captureEvents() {
        getKoin().get<EventBus>().addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    events.add(envelope.event)
                }

                override fun close() = Unit
            },
        )
    }

    private fun executor() = ContainerExecutor(client, pollInterval = Duration.ofMillis(1), retryConfig = fastRetry)

    /** A 404 means the container does not exist, which no retry fixes: the start fails at once. */
    @Test
    fun `a start of a container that does not exist fails at once`() {
        var starts = 0
        doAnswer {
            starts++
            throw NotFoundException("No such container: c1")
        }.whenever(client).startContainer("c1")

        assertThatThrownBy { executor().startAndWaitForCompletion("c1") }
            .isInstanceOf(DockerException::class.java)
            .hasMessageContaining("c1")
        assertThat(starts).isEqualTo(1)
        // docker-java prefixes the status: "Status 404: No such container: c1".
        assertThat(events.filterIsInstance<Event.Docker.ContainerStartError>().map { it.error })
            .singleElement()
            .asString()
            .contains("No such container: c1")
    }

    /** Removing a container that is already gone has nothing left to do, so it succeeds quietly. */
    @Test
    fun `removing a container that is already gone succeeds without a retry or an error`() {
        var removes = 0
        doAnswer {
            removes++
            throw NotFoundException("No such container: c1")
        }.whenever(client).removeContainer("c1", true)

        executor().removeContainer("c1")

        assertThat(removes).isEqualTo(1)
        assertThat(events.filterIsInstance<Event.Docker.ContainerRemoveError>()).isEmpty()
    }

    @Test
    fun `a start that fails on a dropped Docker socket is retried and then waits for the container`() {
        var starts = 0
        doAnswer {
            starts++
            if (starts < 3) throw socketFailure("Broken pipe")
        }.whenever(client).startContainer("c1")
        val inspect = mock<InspectContainerResponse>()
        val state = mock<InspectContainerResponse.ContainerState>()
        whenever(state.running).thenReturn(false)
        whenever(inspect.state).thenReturn(state)
        whenever(client.inspectContainer(any())).thenReturn(inspect)

        assertThat(executor().startAndWaitForCompletion("c1")).isSameAs(state)
        assertThat(starts).isEqualTo(3)
    }

    @Test
    fun `a start that fails for a reason other than I-O fails at once`() {
        var starts = 0
        doAnswer {
            starts++
            throw IllegalArgumentException("invalid container id")
        }.whenever(client).startContainer("c1")

        assertThatThrownBy { executor().startAndWaitForCompletion("c1") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(starts).isEqualTo(1)
    }

    @Test
    fun `a socket error that outlasts every retry is reported as a Docker start failure`() {
        doAnswer { throw socketFailure("Connection refused") }.whenever(client).startContainer("c1")

        assertThatThrownBy { executor().startAndWaitForCompletion("c1") }
            .isInstanceOf(DockerException::class.java)
            .hasMessageContaining("Connection refused")
    }

    @Test
    fun `a remove that fails on a dropped Docker socket is retried`() {
        var removes = 0
        doAnswer {
            removes++
            if (removes < 2) throw socketFailure("Broken pipe")
        }.whenever(client).removeContainer("c1", true)

        executor().removeContainer("c1")

        assertThat(removes).isEqualTo(2)
    }

    @Test
    fun `a remove of a container that is already gone reports nothing`() {
        doAnswer { throw NotFoundException("No such container: c1") }.whenever(client).removeContainer("c1", true)

        executor().removeContainer("c1")

        assertThat(events.filterIsInstance<Event.Docker.ContainerRemoveError>()).isEmpty()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("removeFailures")
    fun `a remove that fails is reported as an event and does not throw`(
        failure: Exception,
        expectedMessage: String,
    ) {
        doAnswer { throw failure }.whenever(client).removeContainer("c1", true)

        executor().removeContainer("c1")

        assertThat(events.filterIsInstance<Event.Docker.ContainerRemoveError>().map { it.error })
            .singleElement()
            .asString()
            .contains(expectedMessage)
    }

    @Test
    fun `a JVM error while removing a container is not swallowed`() {
        doAnswer { throw OutOfMemoryError("heap") }.whenever(client).removeContainer("c1", true)

        assertThatThrownBy { executor().removeContainer("c1") }.isInstanceOf(OutOfMemoryError::class.java)
        assertThat(events.filterIsInstance<Event.Docker.ContainerRemoveError>()).isEmpty()
    }

    companion object {
        /** What the client seam throws for a socket docker-java could not use. */
        fun socketFailure(message: String) =
            DockerException("Docker could not reach the daemon: $message", RuntimeException(IOException(message)))

        @JvmStatic
        fun removeFailures(): Stream<Arguments> =
            Stream.of(
                Arguments.of(ConflictException("removal of container c1 is already in progress"), "already in progress"),
                Arguments.of(InternalServerErrorException("daemon error"), "daemon error"),
                Arguments.of(DockerClientException("client failure"), "client failure"),
                Arguments.of(java.io.UncheckedIOException(IOException("Stream closed")), "Stream closed"),
                Arguments.of(IllegalStateException("Connection pool shut down"), "Connection pool shut down"),
                Arguments.of(RuntimeException("Container not found"), "Container not found"),
            )
    }
}
