package com.rustyrazorblade.easydblab.kernel.retry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * [pollUntilWithin]: a [pollUntil] bounded by a timeout instead of a count. It returns the first
 * result the condition accepts, or the last one when the timeout passes, and leaves to the caller
 * what an unmet result means. Its predicate decides which failed looks are retried.
 */
class PollUntilWithinTest {
    private val looks = AtomicInteger(0)

    private fun poll(
        timeout: Duration = Duration.ofSeconds(5),
        interval: Duration = Duration.ofMillis(1),
        isTransient: (Throwable) -> Boolean = { true },
        look: () -> String,
    ): String =
        pollUntilWithin(
            operationName = "test-poll",
            timeout = timeout,
            interval = interval,
            isTransient = isTransient,
            done = { it == "ready" },
        ) {
            looks.incrementAndGet()
            look()
        }

    /** The look that converges is the last one, whatever the interval; zero means no attempt limit. */
    @ParameterizedTest(name = "interval {0} ms, ready on look 50")
    @ValueSource(longs = [0, 1])
    fun `returns the first accepted result with one look per attempt`(intervalMs: Long) {
        val result = poll(interval = Duration.ofMillis(intervalMs)) { if (looks.get() < 50) "pending" else "ready" }

        assertThat(result).isEqualTo("ready")
        assertThat(looks.get()).isEqualTo(50)
    }

    /** An interval under 1 ms waits 0 ms between looks, as resilience4j counts in millis, so it polls like zero. */
    @Test
    fun `a sub-millisecond interval polls like a zero interval`() {
        val result = poll(interval = Duration.ofNanos(500)) { if (looks.get() < 50) "pending" else "ready" }

        assertThat(result).isEqualTo("ready")
        assertThat(looks.get()).isEqualTo(50)
    }

    /** The timeout is long enough for many looks on a slow host: a short one can pass during the first look's warm-up. */
    @Test
    fun `returns the last result, without throwing, when the timeout passes`() {
        val result = poll(timeout = Duration.ofMillis(500)) { "pending-${looks.get()}" }

        assertThat(looks.get()).isGreaterThan(1)
        assertThat(result).isEqualTo("pending-${looks.get()}")
    }

    /** A zero interval sets no attempt limit, so only the deadline can end this poll. The timeout leaves room for many looks on a slow host. */
    @Test
    @Timeout(5)
    fun `a zero interval poll is ended by the deadline alone`() {
        val result = poll(timeout = Duration.ofMillis(500), interval = Duration.ZERO) { "pending-${looks.get()}" }

        assertThat(looks.get()).isGreaterThan(1)
        assertThat(result).isEqualTo("pending-${looks.get()}")
    }

    /** A timeout under one interval still looks again, at the deadline, not one interval later. */
    @Test
    fun `a timeout shorter than the interval looks again at the deadline`() {
        val started = System.nanoTime()

        val result = poll(timeout = Duration.ofMillis(200), interval = Duration.ofSeconds(10)) { "pending" }

        assertThat(result).isEqualTo("pending")
        assertThat(looks.get()).isEqualTo(2)
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5))
    }

    @Test
    fun `an interrupt during the wait is an InterruptedException`() {
        try {
            Thread.currentThread().interrupt()

            assertThatThrownBy { poll(interval = Duration.ofSeconds(1)) { "pending" } }.isInstanceOf(InterruptedException::class.java)
            assertThat(looks.get()).isEqualTo(1)
            assertThat(Thread.currentThread().isInterrupted).isTrue()
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `a failure the predicate names is retried within the timeout`() {
        val result = poll(isTransient = { it is IOException }) { if (looks.get() < 3) throw IOException("reset") else "ready" }

        assertThat(result).isEqualTo("ready")
        assertThat(looks.get()).isEqualTo(3)
    }

    @Test
    fun `a failure the predicate does not name ends the poll at once`() {
        val defect = IllegalStateException("a defect")

        assertThatThrownBy { poll(isTransient = { it is IOException }) { throw defect } }.isSameAs(defect)
        assertThat(looks.get()).isEqualTo(1)
    }
}
