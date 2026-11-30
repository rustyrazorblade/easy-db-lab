package com.rustyrazorblade.easydblab.kernel.retry

import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import java.time.Duration
import java.time.Instant

// The provider-neutral polls: run a look under RetryPolicies.createPollUntilRetryConfig until a
// result satisfies a condition. A provider's waits that throw its own timeout exception build on
// these in the provider's adapter (AWS: providers.aws.pollUntilOrTimeout).

private val log = KotlinLogging.logger {}

/**
 * Runs [poll] under [RetryPolicies.createPollUntilRetryConfig] and returns the first result [done]
 * accepts, or the last result when none is accepted within [maxAttempts] looks or before
 * [deadline]. Each failed look that is retried is logged; the last look's exception is rethrown.
 * An interrupted look ends the poll at once, with the thread's interrupt flag set again.
 *
 * @param operationName Name of the poll for logging and metrics
 * @param deadline when set, no look starts after it, however many attempts remain
 * @param isTransient which failed looks are retried; any other failure ends the poll at once
 */
fun <T> pollUntil(
    operationName: String,
    maxAttempts: Int,
    interval: Duration,
    deadline: Instant? = null,
    isTransient: (Throwable) -> Boolean = { true },
    done: (T) -> Boolean,
    poll: () -> T,
): T {
    val retry =
        Retry.of(
            operationName,
            RetryPolicies.createPollUntilRetryConfig(maxAttempts, interval, done, deadline, isTransient = isTransient),
        )
    retry.eventPublisher.onRetry { event ->
        event.lastThrowable?.let { e -> log.warn(e) { "$operationName: a look failed; retrying" } }
    }
    // Checked, so a look that throws a checked exception (OkHttp's IOException) is retried too.
    return try {
        Retry.decorateCheckedSupplier(retry) { poll() }.get()
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw e
    }
}

/**
 * Polls like [pollUntil] for at most [timeout], [interval] apart, and returns the first result
 * [done] accepts, or the last result when none is accepted in time. The attempt budget is what
 * fits in [timeout] (every look, without limit, when [interval] is zero) and the wall-clock
 * deadline is [timeout] from now, so a slow look cannot stretch the wait. The caller decides what
 * an unmet result means; a neutral wait that must fail throws [PollTimeoutException].
 *
 * @param operationName Name of the poll for logging and metrics
 * @param isTransient which failed looks are retried; any other failure ends the poll at once
 */
fun <T> pollUntilWithin(
    operationName: String,
    timeout: Duration,
    interval: Duration,
    isTransient: (Throwable) -> Boolean = { true },
    done: (T) -> Boolean,
    poll: () -> T,
): T {
    val maxAttempts =
        when {
            interval.isZero -> Int.MAX_VALUE
            else -> (timeout.toMillis() / interval.toMillis() + 1).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        }
    return pollUntil(operationName, maxAttempts, interval, Instant.now().plus(timeout), isTransient, done, poll)
}
