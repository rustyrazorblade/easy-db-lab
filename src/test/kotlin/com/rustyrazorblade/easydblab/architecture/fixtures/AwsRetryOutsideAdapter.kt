package com.rustyrazorblade.easydblab.architecture.fixtures

import com.rustyrazorblade.easydblab.providers.aws.RetryUtil
import com.rustyrazorblade.easydblab.providers.aws.pollUntilOrTimeout
import com.rustyrazorblade.easydblab.providers.aws.withVpcAutoCidrRetry
import io.github.resilience4j.retry.RetryConfig
import java.time.Duration

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * outside the AWS adapter packages that retries and polls through the AWS ones. The test imports it
 * alone to prove the rule fails on it.
 */
class AwsRetryOutsideAdapter {
    fun config(): RetryConfig = RetryUtil.createAwsRetryConfig<Unit>()

    fun await(): String = pollUntilOrTimeout("a thing", Duration.ZERO, Duration.ZERO, done = { true }) { "done" }

    fun createVpc(): String = withVpcAutoCidrRetry { "vpc" }
}
