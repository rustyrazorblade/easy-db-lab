package com.rustyrazorblade.easydblab.kernel.retry

import com.rustyrazorblade.easydblab.common.Constants
import io.github.resilience4j.retry.RetryConfig
import java.io.IOException
import java.net.BindException
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * The resilience4j retry policies that name no cloud provider: generic network calls, boolean and
 * result polls, and a local port bind.
 *
 * They live in `kernel/` because commands, services and every provider adapter use them, and a
 * caller that is not AWS code must not import `providers.aws` to retry. A policy that matches a
 * provider's exceptions stays in that provider's adapter (AWS: `providers.aws.RetryUtil`); Docker's
 * policies live beside the Docker client in `providers.docker`.
 */
object RetryPolicies {
    /**
     * Creates retry configuration for generic network operations.
     *
     * General network operations:
     * - Standard retry count (3 attempts)
     * - Retries on IOException (network errors)
     * - Retries on RuntimeException (transient failures)
     *
     * Exponential backoff: 1s, 2s, 4s
     *
     * @return RetryConfig configured for network operations
     */
    fun <T> createNetworkRetryConfig(): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Retry.MAX_NETWORK_RETRIES)
            .intervalFunction { attemptCount ->
                // Exponential backoff: 1s, 2s, 4s
                Constants.Retry.EXPONENTIAL_BACKOFF_BASE_MS * (1L shl (attemptCount - 1))
            }.retryOnException { throwable ->
                throwable is IOException || throwable is RuntimeException
            }.build()

    /**
     * Creates retry configuration for polling a check that returns a boolean until it is `true`.
     *
     * The check returns a boolean, not an exception: `false` means the awaited state has not
     * arrived yet, so the retry is on the result. When the attempts run out the last result,
     * `false`, is returned. The interval is a parameter so tests can run every attempt without
     * sleeping. Used for the pre-K3s probe of the control node over the tailnet
     * ([Constants.Tailscale.REACHABILITY_MAX_ATTEMPTS]) and for the final stderr EMR uploads
     * for a failed step (`AwsConstants.EMR.FINAL_STDERR_MAX_ATTEMPTS` in `:target-aws`).
     *
     * Fixed interval: [retryInterval] between attempts, up to [maxAttempts] attempts
     *
     * @param maxAttempts how many times to run the check
     * @param retryInterval how long to wait between checks
     * @return RetryConfig configured for the poll
     */
    fun createBooleanPollRetryConfig(
        maxAttempts: Int,
        retryInterval: Duration,
    ): RetryConfig =
        RetryConfig
            .custom<Boolean>()
            .maxAttempts(maxAttempts)
            .intervalFunction { _ -> retryInterval.toMillis() }
            .retryOnResult { done -> !done }
            .build()

    /**
     * Creates retry configuration for starting a local listener whose port can be taken between
     * choosing it and binding it — the SOCKS5 proxy's `ssh -D`, when two workspaces start a proxy
     * at the same moment.
     *
     * Retries only on [BindException]: the caller selects a new port on every attempt, so a
     * collision is resolved by the next one. Any other failure is not a port collision and is not
     * retried.
     *
     * Fixed interval: [Constants.Proxy.PORT_BIND_RETRY_INTERVAL_MS] between attempts, up to
     * [Constants.Proxy.PORT_BIND_MAX_ATTEMPTS] attempts
     *
     * @return RetryConfig configured for a local port bind collision
     */
    fun createLocalPortBindRetryConfig(): RetryConfig =
        RetryConfig
            .custom<Any>()
            .maxAttempts(Constants.Proxy.PORT_BIND_MAX_ATTEMPTS)
            .waitDuration(Duration.ofMillis(Constants.Proxy.PORT_BIND_RETRY_INTERVAL_MS))
            .retryExceptions(BindException::class.java)
            .build()

    /**
     * Creates retry configuration for polling a condition at a fixed interval.
     *
     * - A result for which [done] is false is retried, [interval] apart, up to [maxAttempts]
     *   looks; after the last look that result is returned, not thrown
     * - Any exception from a look but an interrupt is treated as transient (a dropped API call, a
     *   SOCKS hiccup during a wait that lasts minutes) and retried within the same budget; the poll
     *   fails only when the last look throws. That includes checked ones such as OkHttp's
     *   IOException, so run it with resilience4j's checked decorators, as [pollUntil] does
     * - An InterruptedException ends the poll at once: the thread was asked to stop
     *
     * - When [deadline] is set, nothing is retried once it has passed, so the wait is bounded by the
     *   wall clock rather than by how long each look takes. Each wait is cut to the time left, so
     *   the poll never sleeps past the deadline: the last look may start at it, never after it
     * - [clock] is what the deadline and the time left are read from, so a test can hold or move time
     *
     * Only the kernel polls in `PollUntil.kt` build it: a poll built by hand would skip their retry
     * logging and their interrupt rule.
     *
     * @param maxAttempts the most looks to make
     * @param interval how long to wait between looks
     * @param done whether a look's result ends the poll
     * @param deadline when set, the instant after which no further look is made
     * @param isTransient which exceptions are retried; any other
     *   exception fails the poll at once (default: every exception is transient)
     * @param clock the clock [deadline] is read against
     * @return RetryConfig configured for a fixed-interval poll
     */
    internal fun <T> createPollUntilRetryConfig(
        maxAttempts: Int,
        interval: Duration,
        done: (T) -> Boolean,
        deadline: Instant? = null,
        isTransient: (Throwable) -> Boolean = { true },
        clock: Clock = Clock.systemUTC(),
    ): RetryConfig {
        fun beforeDeadline() = deadline == null || clock.instant().isBefore(deadline)

        fun waitMillis(): Long {
            val wait = if (deadline == null) interval else minOf(interval, Duration.between(clock.instant(), deadline))
            return wait.toMillis().coerceAtLeast(0L)
        }
        return RetryConfig
            .custom<T>()
            .maxAttempts(maxAttempts)
            .intervalFunction { _ -> waitMillis() }
            .retryOnResult { result -> !done(result) && beforeDeadline() }
            .retryOnException { it !is InterruptedException && isTransient(it) && beforeDeadline() }
            .build()
    }
}
