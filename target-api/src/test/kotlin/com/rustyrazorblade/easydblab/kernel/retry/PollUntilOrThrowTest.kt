package com.rustyrazorblade.easydblab.kernel.retry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * [pollUntilOrThrow]: a [pollUntilWithin] that fails when the condition never holds. It returns the
 * first accepted result, and otherwise throws the caller's timeout exception (by default
 * [PollTimeoutException]) with the one shared message.
 */
class PollUntilOrThrowTest {
    private val looks = AtomicInteger(0)

    private fun readyOnLook(n: Int): () -> String = { if (looks.incrementAndGet() < n) "pending" else "ready" }

    @Test
    fun `returns the first accepted result`() {
        val result =
            pollUntilOrThrow("the thing", Duration.ofSeconds(5), Duration.ZERO, done = { it == "ready" }, poll = readyOnLook(3))

        assertThat(result).isEqualTo("ready")
        assertThat(looks.get()).isEqualTo(3)
    }

    @Test
    fun `throws PollTimeoutException naming the wait and the timeout when the condition never holds`() {
        assertThatThrownBy {
            pollUntilOrThrow<String>("the thing", Duration.ofMillis(30), Duration.ofMillis(1), done = { it == "ready" }) { "pending" }
        }.isInstanceOf(PollTimeoutException::class.java)
            .hasMessage("Timeout waiting for the thing after 30ms")
    }

    @Test
    fun `throws the caller's timeout exception when one is given`() {
        class ProviderTimeout(
            message: String,
            cause: Throwable?,
        ) : RuntimeException(message, cause)

        assertThatThrownBy {
            pollUntilOrThrow<String>(
                "the thing",
                Duration.ofMillis(30),
                Duration.ofMillis(1),
                timeoutException = ::ProviderTimeout,
                done = { it == "ready" },
            ) { "pending" }
        }.isInstanceOf(ProviderTimeout::class.java)
            .hasMessage("Timeout waiting for the thing after 30ms")
    }

    @Test
    fun `the timeout carries the last failure the caller kept as its cause`() {
        val lookupFailure = IllegalStateException("connection refused")

        assertThatThrownBy {
            pollUntilOrThrow<String>(
                "the thing",
                Duration.ofMillis(30),
                Duration.ofMillis(1),
                lastFailure = { lookupFailure },
                done = { it == "ready" },
            ) { "pending" }
        }.isInstanceOf(PollTimeoutException::class.java)
            .hasCause(lookupFailure)
    }
}
