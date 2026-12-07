package com.rustyrazorblade.easydblab.providers.aws.ssm

import com.rustyrazorblade.easydblab.providers.ssh.SshNotReadyException

/**
 * An SSM port-forwarding session exited, or timed out, before it reported that it was listening.
 *
 * The usual cause on a fresh node is `TargetNotConnected`: the node's SSM agent has not registered
 * yet. That is transient, so the exception is unchecked on purpose: the SSH operations retry
 * (`DefaultRemoteOperationsService.defaultRetryConfig`) retries only `SshException` and
 * [RuntimeException], so a checked exception of another type would abort on the first attempt.
 * `up`'s SSH-readiness wait asks `isSshNotReady`, which matches this exception through the neutral
 * [SshNotReadyException] it extends. That is the type code outside the AWS adapter catches.
 *
 * @property instanceId the instance the session targeted
 * @property transcript the most recent Session Manager plugin output, which names the real cause
 */
class SsmForwardNotReadyException(
    val instanceId: String,
    val transcript: String,
    reason: String,
    cause: Throwable? = null,
) : SshNotReadyException("$reason Session Manager plugin output:\n$transcript", cause)
