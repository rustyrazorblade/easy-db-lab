package com.rustyrazorblade.easydblab.kernel.retry

import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CancellationException

// The provider-neutral polls: run a look under RetryPolicies.createPollUntilRetryConfig until a
// result satisfies a condition. pollUntil is the one core; pollUntilDeadlineFailFast,
// pollUntilDeadlineRetryFailures, pollUntilWithin and pollUntilOrThrow are thin wrappers over it
// that pick the bound. A provider's waits that throw its own timeout exception build on these in
// the provider's adapter (AWS: providers.aws.pollUntilOrTimeout).

private val log = KotlinLogging.logger {}

/**
 * Runs [poll] under [RetryPolicies.createPollUntilRetryConfig] and returns the first result [done]
 * accepts, or the last result when none is accepted within [maxAttempts] looks or before
 * [deadline]. Each failed look that is retried is logged; the last look's exception is rethrown.
 *
 * How an interrupt ends the poll, always with the thread's interrupt flag set again:
 * - A look that throws [InterruptedException] ends the poll at once with that exception.
 * - An interrupt during the wait after an unmet result is an [InterruptedException] whose cause is
 *   resilience4j's [CancellationException].
 * - An interrupt during the wait after a failed look rethrows that look's failure (resilience4j).
 *
 * With a [deadline], the wait before a look is cut to the time left, so the last look may start at
 * the deadline, never after it. [clock] is read for the deadline: a fixed clock with a future
 * deadline never ends a deadline-only poll, so a test clock must advance.
 *
 * @param operationName Name of the poll for logging and metrics
 * @param deadline when set, no look starts after it, however many attempts remain
 * @param isTransient which failed looks are retried; any other failure ends the poll at once
 * @param clock the clock [deadline] is read against
 */
fun <T> pollUntil(
    operationName: String,
    maxAttempts: Int,
    interval: Duration,
    deadline: Instant? = null,
    isTransient: (Throwable) -> Boolean = { true },
    clock: Clock = Clock.systemUTC(),
    done: (T) -> Boolean,
    poll: () -> T,
): T {
    val retry =
        Retry.of(
            operationName,
            RetryPolicies.createPollUntilRetryConfig(maxAttempts, interval, done, deadline, isTransient, clock),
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
    } catch (e: CancellationException) {
        throw interruptedBetweenLooks(operationName, e)
    }
}

/**
 * What a [CancellationException] from the poll is: resilience4j sets the interrupt flag and throws
 * one when the wait after an unmet result is interrupted, which is an [InterruptedException] with
 * the cancellation as its cause. A cancellation with no interrupt is returned as it is.
 */
private fun interruptedBetweenLooks(
    operationName: String,
    e: CancellationException,
): Exception =
    if (Thread.currentThread().isInterrupted) {
        InterruptedException("$operationName was interrupted between looks").apply { initCause(e) }
    } else {
        e
    }

/**
 * Polls like [pollUntil] until [deadline], [interval] apart, and returns the first result [done]
 * accepts, or the last result when none is accepted in time. The deadline alone bounds it: no
 * attempt count, so a slow look cannot stretch the wait and a fast one cannot end it early. A zero
 * [interval] looks back to back until the deadline.
 *
 * A look that throws ends the poll at once with that exception: the bring-up waits, where a failed
 * look is a fault for the caller to judge. [pollUntilDeadlineRetryFailures] is the same poll for
 * callers that look again after a failure. The name states the rule at each call site.
 *
 * @param operationName Name of the poll for logging and metrics
 * @param clock the clock [deadline] is read against
 */
fun <T> pollUntilDeadlineFailFast(
    operationName: String,
    interval: Duration,
    deadline: Instant,
    clock: Clock = Clock.systemUTC(),
    done: (T) -> Boolean,
    poll: () -> T,
): T = pollUntil(operationName, Int.MAX_VALUE, interval, deadline, { false }, clock, done, poll)

/**
 * Polls like [pollUntilDeadlineFailFast], but a look that throws is looked at again until the
 * deadline; only the last look's failure ends the poll. This is for waits whose looks cross a
 * network that drops calls (the namespace and Tempo waits).
 *
 * @param operationName Name of the poll for logging and metrics
 * @param clock the clock [deadline] is read against
 */
fun <T> pollUntilDeadlineRetryFailures(
    operationName: String,
    interval: Duration,
    deadline: Instant,
    clock: Clock = Clock.systemUTC(),
    done: (T) -> Boolean,
    poll: () -> T,
): T = pollUntil(operationName, Int.MAX_VALUE, interval, deadline, { true }, clock, done, poll)

/**
 * Polls like [pollUntil] for at most [timeout], [interval] apart, and returns the first result
 * [done] accepts, or the last result when none is accepted in time. The attempt budget is what
 * fits in [timeout], and never fewer than two looks, so a timeout under one [interval] still looks
 * again at the deadline (every look, without limit, when [interval] is zero). The wall-clock
 * deadline is [timeout] from now, so a slow look cannot stretch the wait. Because of the look cap,
 * a poll whose looks are slow can end before the deadline; a wait that only the deadline may end
 * uses [pollUntilDeadlineFailFast] or [pollUntilDeadlineRetryFailures]. The caller decides what an unmet result
 * means; a neutral wait that must fail throws [PollTimeoutException].
 *
 * @param operationName Name of the poll for logging and metrics
 * @param isTransient which failed looks are retried; any other failure ends the poll at once
 * @param clock the clock the deadline is read against
 */
fun <T> pollUntilWithin(
    operationName: String,
    timeout: Duration,
    interval: Duration,
    isTransient: (Throwable) -> Boolean = { true },
    clock: Clock = Clock.systemUTC(),
    done: (T) -> Boolean,
    poll: () -> T,
): T {
    // The poll waits in whole millis, so an interval under 1 ms waits 0 and is bounded by the deadline alone.
    val intervalMs = interval.toMillis()
    val maxAttempts =
        when (intervalMs) {
            0L -> Int.MAX_VALUE
            // At least one wait, so a timeout under one interval still looks again at the deadline.
            else -> ((timeout.toMillis() / intervalMs).coerceAtLeast(1) + 1).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        }
    return pollUntil(operationName, maxAttempts, interval, clock.instant().plus(timeout), isTransient, clock, done, poll)
}

/**
 * Polls like [pollUntilWithin] and returns the first result [done] accepts. When none is accepted
 * within [timeout], throws [timeoutException] (by default [PollTimeoutException]) with the message
 * "Timeout waiting for [what] after ...ms" and, as its cause, what [lastFailure] returns then: a
 * look that reads through a `Result` keeps its last failure there, so the timeout names it.
 * [done] must have no side effects: it is checked again on the final result.
 *
 * @param what what the wait is for, as it reads in the timeout message
 * @param lastFailure the failure behind the last unmet result, if any
 */
fun <T> pollUntilOrThrow(
    what: String,
    timeout: Duration,
    interval: Duration,
    isTransient: (Throwable) -> Boolean = { true },
    timeoutException: (String, Throwable?) -> Exception = ::PollTimeoutException,
    lastFailure: () -> Throwable? = { null },
    clock: Clock = Clock.systemUTC(),
    done: (T) -> Boolean,
    poll: () -> T,
): T {
    val result = pollUntilWithin("wait-for-$what", timeout, interval, isTransient, clock, done, poll)
    if (!done(result)) {
        throw timeoutException("Timeout waiting for $what after ${timeout.toMillis()}ms", lastFailure())
    }
    return result
}
