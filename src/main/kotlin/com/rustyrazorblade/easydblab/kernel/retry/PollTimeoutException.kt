package com.rustyrazorblade.easydblab.kernel.retry

/**
 * Thrown by a provider-neutral wait whose condition never held within its timeout.
 *
 * [pollUntilWithin] returns the last result and leaves the failure to its caller; a caller that
 * must fail throws this, so neutral code never borrows a provider's timeout exception. The AWS
 * waits keep their own (`AwsTimeoutException`, from `providers.aws.pollUntilOrTimeout`).
 */
class PollTimeoutException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
