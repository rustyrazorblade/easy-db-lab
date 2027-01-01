package com.rustyrazorblade.easydblab.kernel.retry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * [pollUntilDeadlineFailFast] and [pollUntilDeadlineRetryFailures]: a [pollUntil] bounded by a
 * deadline alone, read from the caller's clock, that ends at a failed look or looks again. An
 * interrupt while it waits between looks is an [InterruptedException], not resilience4j's
 * `CancellationException`, and the wait never runs past the deadline.
 */
class PollUntilDeadlineTest {
    /** A clock that stays where a look puts it, so a test moves time only between looks. */
    private class MovableClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }

    private var looks = 0

    @Test
    fun `an interrupt while waiting between looks is an InterruptedException with the flag set`() {
        try {
            Thread.currentThread().interrupt()

            assertThatThrownBy {
                pollUntilDeadlineFailFast<Boolean>(
                    "interrupted",
                    Duration.ofSeconds(10),
                    Instant.now().plusSeconds(30),
                    done = { it },
                ) {
                    looks++
                    false
                }
            }.isInstanceOf(InterruptedException::class.java)
            assertThat(Thread.currentThread().isInterrupted).isTrue()
            assertThat(looks).isEqualTo(1)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `an interval longer than the time left does not stretch the wait past the deadline`() {
        val started = System.nanoTime()

        val last =
            pollUntilDeadlineFailFast<Boolean>(
                "capped",
                Duration.ofSeconds(10),
                Instant.now().plusMillis(500),
                done = { it },
            ) { false }

        assertThat(last).isFalse()
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3))
    }

    @Test
    fun `a failed look ends the fail-fast poll at once`() {
        val failure = IllegalStateException("connection reset")

        assertThatThrownBy {
            pollUntilDeadlineFailFast<Boolean>(
                "fail-fast",
                Duration.ZERO,
                Instant.now().plusSeconds(30),
                done = { it },
            ) {
                looks++
                throw failure
            }
        }.isSameAs(failure)
        assertThat(looks).isEqualTo(1)
    }

    @Test
    fun `a failed look is looked at again by the retrying poll`() {
        val last =
            pollUntilDeadlineRetryFailures<Boolean>(
                "retry-failures",
                Duration.ZERO,
                Instant.now().plusSeconds(30),
                done = { it },
            ) {
                looks++
                check(looks >= 3) { "connection reset" }
                true
            }

        assertThat(last).isTrue()
        assertThat(looks).isEqualTo(3)
    }

    /** Each look moves the clock one second and fails; the failure of the look at the deadline is thrown. */
    @Test
    fun `the retrying poll rethrows the last failure at the deadline`() {
        val start = Instant.now().plus(Duration.ofHours(1))
        val clock = MovableClock(start)

        assertThatThrownBy {
            pollUntilDeadlineRetryFailures<Boolean>("last-failure", Duration.ZERO, start.plusSeconds(3), clock, done = { it }) {
                looks++
                clock.now = clock.now.plusSeconds(1)
                error("look $looks failed")
            }
        }.isInstanceOf(IllegalStateException::class.java).hasMessage("look 3 failed")
        assertThat(looks).isEqualTo(3)
    }

    /** The real clock is an hour before the deadline; only the poll's own clock says it has passed. */
    @Test
    fun `a clock already past the deadline makes one look`() {
        val deadline = Instant.now().plus(Duration.ofHours(1))
        val clock = MovableClock(deadline.plusSeconds(1))

        val last =
            pollUntilDeadlineRetryFailures<String>("past", Duration.ZERO, deadline, clock, done = { it == "ready" }) {
                looks++
                if (looks < 100) "pending" else "ready"
            }

        assertThat(last).isEqualTo("pending")
        assertThat(looks).isEqualTo(1)
    }

    /** Each look moves the clock one second; the look that lands on the deadline is the last. */
    @Test
    fun `an advancing clock ends the poll at the deadline`() {
        val start = Instant.now().plus(Duration.ofHours(1))
        val clock = MovableClock(start)

        val last =
            pollUntilDeadlineRetryFailures<String>(
                "advancing",
                Duration.ZERO,
                start.plusSeconds(5),
                clock,
                done = { it == "ready" },
            ) {
                looks++
                clock.now = clock.now.plusSeconds(1)
                if (looks < 100) "pending" else "ready"
            }

        assertThat(last).isEqualTo("pending")
        assertThat(looks).isEqualTo(5)
    }

    /** The poll's clock says 50 ms are left while the real clock says an hour: the wait is the 50 ms. */
    @Test
    fun `the wait is cut to the time left on the poll's clock`() {
        val deadline = Instant.now().plus(Duration.ofHours(1))
        val clock = MovableClock(deadline.minusMillis(50))
        val started = System.nanoTime()

        pollUntilDeadlineRetryFailures<Boolean>("cut", Duration.ofSeconds(10), deadline, clock, done = { it }) {
            looks++
            if (looks == 2) clock.now = deadline
            false
        }

        assertThat(looks).isEqualTo(2)
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3))
    }
}
