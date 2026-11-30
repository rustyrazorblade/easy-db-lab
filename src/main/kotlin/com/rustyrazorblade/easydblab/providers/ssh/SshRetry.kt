package com.rustyrazorblade.easydblab.providers.ssh

import com.rustyrazorblade.easydblab.Constants
import io.github.resilience4j.retry.RetryConfig
import java.time.Duration

/**
 * The retry policy for connecting to a node whose SSH may not be up yet.
 *
 * It lives beside the SSH client, not in `kernel/retry`, because its predicate [isSshNotReady]
 * matches MINA's exception and the SSM transport's.
 */
object SshRetry {
    /**
     * Creates retry configuration for SSH connection operations.
     *
     * SSH connections during instance boot-up:
     * - High retry count (30 attempts) to accommodate boot time
     * - Fixed 10-second delay between attempts (not exponential)
     * - Total wait time: approximately 5 minutes
     * - Retries on SshException: MINA reports a refused or timed-out connection, and a failed
     *   key exchange or auth while the node is still booting, as SshException
     * - Retries on SsmForwardNotReadyException: under the `ssm` SSH transport, a fresh node's SSM
     *   agent has not registered yet (`TargetNotConnected`)
     * - Fails fast on every other exception, any other IOException included: it will not clear by
     *   waiting
     *
     * SshException is checked, so the caller must decorate with resilience4j's
     * `decorateCheckedRunnable`/`decorateCheckedSupplier`; the plain decorators catch only
     * RuntimeException and would never see it.
     *
     * @param interval the fixed wait between attempts; tests pass a short one
     * @return RetryConfig configured for SSH connection operations
     */
    fun createSshConnectionRetryConfig(
        interval: Duration = Duration.ofMillis(Constants.Retry.SSH_CONNECTION_RETRY_DELAY_MS),
    ): RetryConfig =
        RetryConfig
            .custom<Unit>()
            .maxAttempts(Constants.Retry.MAX_SSH_CONNECTION_RETRIES)
            .intervalFunction { _ -> interval.toMillis() }
            .retryOnException(::isSshNotReady)
            .build()
}
