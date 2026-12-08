package com.rustyrazorblade.easydblab.providers.ssh

import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.ssh.ISSHClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/**
 * [RegionalRemoteOperations] hands a region's hosts to the shared service or to connections of their
 * own, as its route function says. What it opens it must close: the connections when any were
 * opened, else the route. Which regions get a route is the destination's rule; the AWS one is tested
 * in `target-aws`'s `AwsRegionRoutesTest`.
 */
internal class RegionalRemoteOperationsTest {
    private val shared: RemoteOperationsService = mock()
    private val route = CountingRoute()
    private val connections = CountingConnections()
    private val connectionsOpened = AtomicInteger()

    /** A route of its own for [OTHER_REGION] only; every other region is reached by the shared service. */
    private val operations =
        RegionalRemoteOperations(
            shared = shared,
            regionalRoute = { region -> route.takeIf { region == OTHER_REGION } },
            connectionsOver = {
                connectionsOpened.incrementAndGet()
                connections
            },
        )

    @Test
    fun `a region with no route of its own uses the shared service`() {
        operations.forRegion(PROFILE_REGION).use { remote ->
            assertThat(remote).isInstanceOf(RegionRemote.Shared::class.java)
            assertThat(remote.operations).isSameAs(shared)
        }
    }

    @Test
    fun `a region with a route of its own gets operations of its own`() {
        operations.forRegion(OTHER_REGION).use { remote ->
            assertThat(remote).isInstanceOf(RegionRemote.Own::class.java)
            assertThat(remote.operations).isNotSameAs(shared)
        }
    }

    @Test
    fun `holding a region's operations without running anything opens no connections and closes the route`() {
        operations.forRegion(OTHER_REGION).use { remote ->
            assertThat(remote.operations).isNotNull()
            assertThat(connectionsOpened).hasValue(0)
        }

        assertThat(connectionsOpened).hasValue(0)
        assertThat(route.closed).hasValue(1)
        assertThat(connections.stopped).hasValue(0)
    }

    @Test
    fun `closing a region route that was used stops its connections`() {
        operations.forRegion(OTHER_REGION).use { remote ->
            remote.operations.download(HOST, "/etc/hostname", Path.of("unused"))
        }

        assertThat(connectionsOpened).hasValue(1)
        assertThat(connections.stopped).hasValue(1)
        assertThat(connections.connectionsAsked).hasValue(1)
    }

    @Test
    fun `closing the shared service leaves it open`() {
        operations.forRegion(PROFILE_REGION).close()

        assertThat(route.closed).hasValue(0)
        assertThat(connections.stopped).hasValue(0)
    }

    /** A route that counts how often it was closed. */
    private class CountingRoute : SshRoute {
        val closed = AtomicInteger()

        override fun endpoint(host: Host): SshEndpoint = SshEndpoint(host.public, 22)

        override fun proxyCommand(host: Host): String? = null

        override val tunnelVerifyAttempts: Int = 1

        override val authTimeout = null

        override fun close() {
            closed.incrementAndGet()
        }
    }

    /** Connections that count requests and stops, handing out a mock client. */
    private class CountingConnections : SSHConnectionProvider {
        val stopped = AtomicInteger()
        val connectionsAsked = AtomicInteger()

        override fun getConnection(host: Host): ISSHClient {
            connectionsAsked.incrementAndGet()
            return mock()
        }

        override fun discard(host: Host) = Unit

        override fun stop() {
            stopped.incrementAndGet()
        }
    }

    companion object {
        private const val PROFILE_REGION = "us-west-2"
        private const val OTHER_REGION = "us-east-2"
        private val HOST =
            Host(public = "3.1.2.3", private = "10.0.0.7", alias = "builder", availabilityZone = "us-east-2a", instanceId = "i-0abc")
    }
}
