package com.rustyrazorblade.easydblab.services.bringup

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventContext
import com.rustyrazorblade.easydblab.exceptions.RemoteCommandFailedException
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs one step of one node's pipeline under its [StepPolicy]: each attempt on its own virtual
 * thread, bounded by the policy's timeout, retried through resilience4j, and stopped at once when
 * the node's instance ends. It emits the step's start, completion and failure events.
 *
 * The attempt runs on a thread of its own so a timeout or an ended instance can abandon it; the
 * attempt thread is interrupted and carries the caller's command name, so its events keep it.
 * An interrupt of the caller (the control node failed, or `up` is stopping) is never retried: it
 * interrupts the attempt, waits once, up to [abandonGrace], for it to stop, and is rethrown; one
 * still running after the grace is reported as `Provision.AttemptAbandoned` and left behind. An
 * attempt whose instance ended is interrupted and not waited for: its instance is gone, and the
 * step returns at once so the replacement can start.
 *
 * A timed-out attempt is interrupted, then waited for up to [abandonGrace], so the next attempt
 * never runs beside it on the same instance. One that does not stop in time fails the step with
 * no retry: the instance is busy with work nothing is waiting for, so only a new one can help.
 *
 * @param retryInterval the pause between attempts; tests pass zero
 * @param abandonGrace how long a timed-out attempt has to stop after its interrupt
 * @param mark prints a line under a node that is kept in its output tail; it marks each attempt
 *   after the first, so a failure report shows which attempt a line came from
 */
class StepRunner(
    private val eventBus: EventBus,
    private val health: HealthLatch,
    private val retryInterval: Duration = Duration.ofSeconds(Constants.Scale.STEP_RETRY_INTERVAL_SECONDS),
    private val abandonGrace: Duration = Duration.ofSeconds(Constants.Scale.ATTEMPT_STOP_GRACE_SECONDS),
    private val mark: (alias: String, text: String) -> Unit = { _, _ -> },
) {
    /**
     * Runs [action] for [alias]'s [step] until it succeeds, its attempts run out, or [instanceEnded]
     * completes with the state the provider reported. [action] receives the attempt number, from 1.
     */
    fun <T> run(
        alias: String,
        step: PipelineStep,
        policy: StepPolicy,
        instanceEnded: CompletableFuture<String>,
        action: (attempt: Int) -> T,
    ): StepOutcome<T> {
        val attempts = AtomicInteger()
        val retry = Retry.of("$alias-${step.wireName}", retryConfig<T>(policy.attempts))
        val attempt = Attempt(alias, step, policy, instanceEnded, action)
        return try {
            StepOutcome.Succeeded(Retry.decorateCheckedSupplier(retry) { attempt.run(attempts.incrementAndGet()) }.get())
        } catch (e: AttemptFailed) {
            // resilience4j answers an interrupt of its pause between attempts by setting the flag
            // again and rethrowing the last failure: the step was interrupted, not failed.
            if (Thread.interrupted()) throw InterruptedException("$alias ${step.wireName} interrupted between attempts")
            StepOutcome.Failed(e.reason, policy.replaceable)
        } catch (e: InstanceEnded) {
            StepOutcome.InstanceEnded(e.state)
        } catch (e: AttemptStuck) {
            StepOutcome.Failed(e.reason, policy.replaceable)
        }
    }

    /**
     * Up to [maxAttempts] attempts, [retryInterval] apart. Only an attempt's own failure is
     * retried: an ended instance, an interrupt or any other exception fails the step at once. An
     * attempt may throw a checked exception (SSH), hence `decorateCheckedSupplier` in [run].
     */
    private fun <T> retryConfig(maxAttempts: Int): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(maxAttempts)
            .intervalFunction { _ -> retryInterval.toMillis() }
            .retryOnException { it is AttemptFailed }
            .build()

    /** One step's attempts, sharing what every attempt needs. */
    private inner class Attempt<T>(
        private val alias: String,
        private val step: PipelineStep,
        private val policy: StepPolicy,
        private val instanceEnded: CompletableFuture<String>,
        private val action: (Int) -> T,
    ) {
        /** Runs attempt [number], and throws what the retry acts on when it did not succeed. */
        fun run(number: Int): T =
            when (val result = forgivingRun(number)) {
                is AttemptResult.Done -> result.value
                is AttemptResult.Ended -> throw InstanceEnded(result.state)
                is AttemptResult.Error -> throw AttemptFailed(result.reason)
                is AttemptResult.Stuck -> throw AttemptStuck(result.reason)
            }

        /** Runs attempt [number]; a failure while the control plane was unhealthy is forgiven and run again. */
        private tailrec fun forgivingRun(number: Int): AttemptResult<T> {
            val ended = instanceEnded.getNow(null)
            if (ended != null) return AttemptResult.Ended(ended)
            if (number > 1) mark(alias, "${step.wireName} attempt $number")
            eventBus.emit(Event.Provision.NodeStepStarted(alias, step.wireName, number))
            val began = System.nanoTime()
            val periodsBefore = health.unhealthyPeriods
            val result = once(number)
            val forgiven =
                result is AttemptResult.Error &&
                    policy.forgiveWhileUnhealthy &&
                    (health.unhealthyPeriods != periodsBefore || !health.healthy)
            if (!forgiven) {
                report(number, result, began)
                return result
            }
            health.awaitHealthy()
            return forgivingRun(number)
        }

        private fun report(
            number: Int,
            result: AttemptResult<T>,
            began: Long,
        ) {
            when (result) {
                is AttemptResult.Done -> {
                    val durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
                    eventBus.emit(Event.Provision.NodeStepCompleted(alias, step.wireName, number, durationMs))
                }
                is AttemptResult.Stuck ->
                    eventBus.emit(
                        Event.Provision.NodeStepFailed(alias, step.wireName, number, policy.attempts, result.reason, willRetry = false),
                    )
                is AttemptResult.Error -> {
                    val willRetry = number < policy.attempts
                    eventBus.emit(
                        Event.Provision.NodeStepFailed(alias, step.wireName, number, policy.attempts, result.reason, willRetry),
                    )
                }
                is AttemptResult.Ended -> Unit
            }
        }

        private fun once(number: Int): AttemptResult<T> {
            val commandName = EventContext.current()
            val outcome = CompletableFuture<T>()
            val worker =
                Thread.ofVirtual().name("$alias-${step.wireName}-$number").start {
                    commandName?.let(EventContext::push)
                    // Every throwable, an Error too, goes to the future: a worker that died with it uncompleted would hang the step.
                    runCatching { action(number) }.fold(outcome::complete, outcome::completeExceptionally)
                }
            return try {
                CompletableFuture.anyOf(outcome, instanceEnded).get(policy.timeout.toMillis(), TimeUnit.MILLISECONDS)
                finished(outcome, worker)
            } catch (_: TimeoutException) {
                abandon(worker)
            } catch (_: ExecutionException) {
                finished(outcome, worker)
            } catch (e: InterruptedException) {
                stopInterrupted(worker, number)
                throw e
            }
        }

        /** Interrupts [worker] and waits up to the grace for it to stop; true when it stopped. */
        private fun stop(worker: Thread): Boolean {
            worker.interrupt()
            return worker.join(abandonGrace)
        }

        /**
         * Stops attempt [number] of a step whose pipeline was interrupted, waiting one grace at most
         * (the caller's interrupt flag is clear here, so the join is not cut short), and reports an
         * attempt still running after it. The wait keeps a stopping pipeline's attempt from writing
         * after `up` has failed.
         */
        private fun stopInterrupted(
            worker: Thread,
            number: Int,
        ) {
            if (worker.isAlive && !stop(worker)) {
                eventBus.emit(Event.Provision.AttemptAbandoned(alias, step.wireName, number, abandonGrace.toMillis()))
            }
        }

        /** Interrupts a timed-out [worker] and waits up to the grace for it to stop. */
        private fun abandon(worker: Thread): AttemptResult<T> {
            val timedOut = "timed out after ${describe(policy.timeout)}"
            return if (stop(worker)) {
                AttemptResult.Error(timedOut)
            } else {
                AttemptResult.Stuck("$timedOut, and the attempt did not stop within ${describe(abandonGrace)}")
            }
        }

        private fun finished(
            outcome: CompletableFuture<T>,
            worker: Thread,
        ): AttemptResult<T> {
            val ended = instanceEnded.getNow(null)
            // A step that failed while its instance ended failed because it ended (a wait on the
            // instance is failed by its end), so the end decides; one that succeeded succeeded.
            return when {
                outcome.isDone && !outcome.isCompletedExceptionally -> AttemptResult.Done(outcome.resultNow())
                ended != null -> {
                    // No wait: the instance is gone and its replacement is a new host. A late line
                    // from this attempt carries the old instance id, so it never enters the new tail.
                    worker.interrupt()
                    AttemptResult.Ended(ended)
                }
                else -> AttemptResult.Error(reasonOf(outcome.exceptionNow()))
            }
        }
    }

    /** One attempt's result, before the policy decides what it means. */
    private sealed interface AttemptResult<out T> {
        data class Done<T>(
            val value: T,
        ) : AttemptResult<T>

        data class Error(
            val reason: String,
        ) : AttemptResult<Nothing>

        data class Ended(
            val state: String,
        ) : AttemptResult<Nothing>

        /** The attempt timed out and did not stop after its interrupt. */
        data class Stuck(
            val reason: String,
        ) : AttemptResult<Nothing>
    }

    /** An attempt failed; resilience4j retries it while attempts remain. */
    private class AttemptFailed(
        val reason: String,
    ) : RuntimeException(reason)

    /** A timed-out attempt is still running; never retried, since the next would run beside it. */
    private class AttemptStuck(
        val reason: String,
    ) : RuntimeException(reason)

    /** The instance ended; never retried. */
    private class InstanceEnded(
        val state: String,
    ) : RuntimeException(state)

    private companion object {
        const val MILLIS_PER_SECOND = 1000L

        /**
         * A failed attempt's reason. A failed remote command gives its one-line summary: the
         * command's output was already printed tagged and is kept in the node's tail, so the
         * reason (and every report that carries it) does not repeat it.
         */
        fun reasonOf(failure: Throwable): String =
            when (failure) {
                is RemoteCommandFailedException -> failure.summary
                else -> failure.message ?: failure::class.java.simpleName
            }

        fun describe(timeout: Duration): String =
            if (timeout.toMillis() < MILLIS_PER_SECOND) "${timeout.toMillis()}ms" else "${timeout.toSeconds()}s"
    }
}
