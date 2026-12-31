package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.kubernetes.KubernetesClientFactory
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterAccess
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientException
import io.netty.channel.ConnectTimeoutException
import io.netty.handler.ssl.SslHandshakeTimeoutException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * How the managed `up`'s kubeconfig bootstrap ends when the cluster API does not answer. A
 * connection or handshake that times out is retried while the endpoint may still be coming up;
 * when it still times out at the end of the bootstrap wait, the failure names the endpoint. If the
 * endpoint was narrowed to some addresses, it also names them and the remedy, because this machine's
 * address is most likely not one of them. A refused connection is retried too but keeps its own failure, and any other
 * failure ends the bootstrap at once, unchanged.
 */
class ServiceAccountKubeconfigTimeoutTest {
    @TempDir
    lateinit var workspace: File

    companion object {
        private const val ENDPOINT = "https://cluster.example.invalid"
        private const val CIDR = "192.0.2.10/32"
        private const val REMEDY = "'init --clean' without '--no-open'"

        /**
         * Runs one bootstrap against a timing-out API before any timed window. The first one loads the
         * retry and logging classes and starts the logging backend, which on some hosts takes seconds
         * (it looks up the host's name); inside a case's window that would leave no time for a second look.
         */
        @JvmStatic
        @BeforeAll
        fun warmUp(
            @TempDir dir: File,
        ) {
            mintAgainst(dir, SslHandshakeTimeoutException("warm-up"), AtomicInteger())
        }

        /** Mints a kubeconfig into [workspace] from an API whose every look throws [failure], counting [looks]. */
        private fun mintAgainst(
            workspace: File,
            failure: Throwable,
            looks: AtomicInteger,
            allowed: String = CIDR,
        ): Throwable? {
            val client =
                mock<KubernetesClient> {
                    on { serviceAccounts() } doAnswer {
                        looks.incrementAndGet()
                        throw failure
                    }
                }
            val factory =
                object : KubernetesClientFactory {
                    override fun createClient(kubeconfigPath: Path): KubernetesClient =
                        error("no kubeconfig is read before the API answers")

                    override fun createClient(config: io.fabric8.kubernetes.client.Config): KubernetesClient = client
                }
            val bootstrap =
                ServiceAccountKubeconfig(
                    workspace,
                    factory,
                    ServiceAccountKubeconfig.Timing(bootstrap = Duration.ofMillis(200), interval = Duration.ofMillis(10)),
                )
            return catchThrowable { bootstrap.mint(ClusterAccess(ENDPOINT, "Y2E=", { "token" }, 1, listOf(allowed))) }
        }

        private fun wrapped(cause: Throwable) = KubernetesClientException("An error has occurred.", cause)

        /** The failure each look throws, whether it is retried, and whether the failure names the endpoint's addresses. */
        @JvmStatic
        fun failures(): List<Arguments> =
            listOf(
                Arguments.of("TLS handshake timeout", wrapped(SslHandshakeTimeoutException("handshake timed out")), true, true),
                Arguments.of("bare TLS handshake timeout", SslHandshakeTimeoutException("handshake timed out"), true, true),
                Arguments.of("connect timeout", wrapped(ConnectTimeoutException("connection timed out")), true, true),
                Arguments.of("socket timeout", wrapped(SocketTimeoutException("timeout")), true, true),
                Arguments.of("refused connection", wrapped(ConnectException("Connection refused")), true, false),
                Arguments.of("forbidden", KubernetesClientException("Forbidden", 403, null), false, false),
            )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("failures")
    fun `an API that never answers ends the bootstrap with the failure the user can act on`(
        case: String,
        failure: Throwable,
        retried: Boolean,
        namesAddresses: Boolean,
    ) {
        val looks = AtomicInteger()

        val thrown = mintAgainst(workspace, failure, looks)

        assertThat(looks.get() > 1).describedAs("$case retried").isEqualTo(retried)
        if (namesAddresses) {
            assertThat(thrown)
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContainingAll(ENDPOINT, CIDR, REMEDY)
                .hasRootCauseInstanceOf(failure.causeChainRoot().javaClass)
        } else {
            assertThat(thrown).isSameAs(failure)
        }
        assertThat(workspace.listFiles().orEmpty()).describedAs("no kubeconfig written").isEmpty()
    }

    @Test
    fun `a timeout on an endpoint that accepts every address names the endpoint, not a remedy about addresses`() {
        val thrown = mintAgainst(workspace, wrapped(SslHandshakeTimeoutException("handshake timed out")), AtomicInteger(), "0.0.0.0/0")

        assertThat(thrown)
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(ENDPOINT)
            .hasMessageNotContaining("--no-open")
            .hasMessageNotContaining("accepts only")
            .hasRootCauseInstanceOf(SslHandshakeTimeoutException::class.java)
    }
}

private fun Throwable.causeChainRoot(): Throwable = generateSequence(this) { it.cause }.last()
