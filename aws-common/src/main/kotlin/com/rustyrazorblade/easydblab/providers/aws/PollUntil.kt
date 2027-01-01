package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilWithin
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.SdkException
import java.io.IOException
import java.time.Duration

/**
 * [pollUntilOrThrow] with the AWS predicate and timeout exception: polls like [pollUntilWithin]
 * for at most [timeout] and returns the first result [done] accepts. A
 * look that fails with a transient error ([isTransientAwsFailure]: a throttle, a 5xx, a network
 * failure) is retried within the same budget, so one throttled describe call does not fail the wait;
 * any other failure (access denied, expired credentials, a bad request, a defect) ends the wait at
 * once with its own exception. When no result satisfies [done] in time, throws
 * [AwsTimeoutException]; this is the one exception every AWS wait raises when it does not converge.
 * A look that keeps failing transiently surfaces its own exception, since that is a failure and not
 * a timeout. [done] must have no side effects: it is checked again on the final result.
 *
 * @param what what the wait is for, as it reads in "Timeout waiting for [what] after ...ms"
 */
fun <T> pollUntilOrTimeout(
    what: String,
    timeout: Duration,
    interval: Duration,
    done: (T) -> Boolean,
    poll: () -> T,
): T =
    pollUntilOrThrow(
        what,
        timeout,
        interval,
        isTransient = ::isTransientAwsFailure,
        timeoutException = ::AwsTimeoutException,
        done = done,
        poll = poll,
    )

/**
 * Whether a failed AWS look is worth repeating: a throttle, a server error, or a failure to reach
 * the service. Everything else will fail the same way on the next look, so a wait that retried it
 * would hold `up` or `down` for its whole timeout before the real cause surfaced.
 *
 * Public because `target-aws` (`EC2InstanceService`) uses it as the transient test of its own wait.
 */
fun isTransientAwsFailure(failure: Throwable): Boolean =
    when (failure) {
        is AwsServiceException -> failure.isThrottlingException || failure.statusCode() >= Constants.HttpStatus.SERVER_ERROR_MIN
        is SdkException -> failure.retryable() || failure.cause is IOException
        is IOException -> true
        else -> false
    }
