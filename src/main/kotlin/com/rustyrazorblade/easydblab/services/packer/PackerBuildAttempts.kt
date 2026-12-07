package com.rustyrazorblade.easydblab.services.packer

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.messageOrString
import com.rustyrazorblade.easydblab.common.runCatchingInterruptibly
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import java.io.File
import java.time.Duration

/** How one `packer build` run ended. */
sealed interface PackerBuildOutcome {
    /** Packer exited 0: the AMI is registered. */
    data object Succeeded : PackerBuildOutcome

    /** Packer exited non-zero, for [failure]'s reason; [logFile] is the attempt's Packer debug log. */
    data class Failed(
        val failure: PackerFailure,
        val logFile: File,
    ) : PackerBuildOutcome
}

/**
 * What to do with a failed attempt's builders. An attempt that runs again always has its builders
 * torn down and not inspected, because diagnostics would only delay the retry; only the last failed
 * attempt's builders are inspected, and they are kept when --keep-on-error asks.
 */
data class CleanupPlan(
    val keep: Boolean,
    val inspect: Boolean,
)

/**
 * What became of a failed attempt's build instances. The next attempt may launch its own builder
 * only when no earlier builder of the same build can still be running, that is after [NotFound] or
 * [Terminated] ([gone]).
 */
sealed interface BuilderCleanup {
    /** True when no builder of this build can still be running, so another attempt may launch one. */
    val gone: Boolean
        get() = this is NotFound || this is Terminated

    /** The builder may still be running, so a new attempt must not launch beside it. */
    sealed interface Unresolved : BuilderCleanup {
        /** Why the builder may still be running. */
        val error: String
    }

    /** No build instance of this build was found. */
    data object NotFound : BuilderCleanup

    /** Every build instance of this build, [instanceIds], was terminated. */
    data class Terminated(
        val instanceIds: List<String>,
    ) : BuilderCleanup

    /** [instanceIds] were left running for --keep-on-error. */
    data class Kept(
        val instanceIds: List<String>,
    ) : BuilderCleanup

    /** This build's instances could not be listed. */
    data class LookupFailed(
        override val error: String,
    ) : Unresolved

    /** The terminate call failed, so [instanceIds] may still be running. */
    data class TerminateFailed(
        val instanceIds: List<String>,
        override val error: String,
    ) : Unresolved

    /** The cleanup itself threw, so nothing is known about the builders. */
    data class CleanupFailed(
        override val error: String,
    ) : Unresolved
}

/**
 * Runs an AMI build again when its SSH session to the builder dropped.
 *
 * A dropped session is a transport failure, not a fault of the build, and each attempt launches a
 * new builder from scratch, so running it again is safe. Any other failure ends the build at once:
 * running a failing script again only repeats it. The policy is a resilience4j retry on the result.
 *
 * It also decides what becomes of each failed attempt's builders ([CleanupPlan]): only the last
 * failed attempt's builders are inspected or kept, so --keep-on-error never leaves a builder up
 * beside the next attempt's.
 *
 * @param keepOnError keep the last failed attempt's builders running for debugging (--keep-on-error)
 * @param maxAttempts total attempts, the first included
 * @param delay pause before the next attempt, after a dropped one's builder is torn down
 */
class PackerBuildAttempts(
    private val keepOnError: Boolean,
    private val maxAttempts: Int = AwsConstants.Packer.MAX_BUILD_ATTEMPTS,
    private val delay: Duration = Duration.ofSeconds(AwsConstants.Packer.BUILD_RETRY_DELAY_SECONDS),
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1, got $maxAttempts" }
    }

    /**
     * Runs [build] until it succeeds, fails for a reason other than a dropped session, or uses up
     * the attempts, and returns the last outcome.
     *
     * After each failed attempt, [cleanUp] deals with its builders as the [CleanupPlan] says; then
     * [report] is told whether another attempt follows. One follows only for a dropped session
     * within the limit whose builders are gone, so a second builder never runs beside one that may
     * still be up.
     *
     * @param build runs one attempt, given its 1-based number
     * @param cleanUp tears down, inspects or keeps the failed attempt's builders as the plan says
     * @param report reports the failed attempt with whether another attempt follows and what
     *   became of its builders
     */
    fun run(
        build: (attempt: Int) -> PackerBuildOutcome,
        cleanUp: (attempt: Int, failed: PackerBuildOutcome.Failed, plan: CleanupPlan) -> BuilderCleanup,
        report: (attempt: Int, failed: PackerBuildOutcome.Failed, willRetry: Boolean, cleanup: BuilderCleanup) -> Unit,
    ): PackerBuildOutcome {
        var attempt = 0
        var retryNext = false
        val config =
            RetryConfig
                .custom<PackerBuildOutcome>()
                .maxAttempts(maxAttempts)
                .intervalFunction { _ -> delay.toMillis() }
                .retryOnResult { retryNext }
                // Only a dropped session runs again: a throw from an attempt or its report is final.
                .retryOnException { false }
                .build()
        return Retry
            .of("packer-build", config)
            .executeSupplier {
                attempt++
                build(attempt).also { outcome ->
                    retryNext =
                        when (outcome) {
                            is PackerBuildOutcome.Succeeded -> false
                            is PackerBuildOutcome.Failed -> afterFailure(attempt, outcome, cleanUp, report)
                        }
                }
            }
    }

    private fun afterFailure(
        attempt: Int,
        failed: PackerBuildOutcome.Failed,
        cleanUp: (Int, PackerBuildOutcome.Failed, CleanupPlan) -> BuilderCleanup,
        report: (Int, PackerBuildOutcome.Failed, Boolean, BuilderCleanup) -> Unit,
    ): Boolean {
        val retryWanted = failed.failure is PackerFailure.SessionDropped && attempt < maxAttempts
        val plan = CleanupPlan(keep = keepOnError && !retryWanted, inspect = !retryWanted)
        // A cleanup that throws still leaves the attempt reported, with its reason and log path;
        // an interrupt is a request to stop, not a failed cleanup.
        val cleanup =
            runCatchingInterruptibly { cleanUp(attempt, failed, plan) }
                .getOrElse { BuilderCleanup.CleanupFailed(it.messageOrString()) }
        val willRetry = retryWanted && cleanup.gone
        report(attempt, failed, willRetry, cleanup)
        return willRetry
    }
}
