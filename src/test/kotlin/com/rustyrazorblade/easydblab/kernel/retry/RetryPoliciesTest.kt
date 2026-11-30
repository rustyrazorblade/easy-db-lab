package com.rustyrazorblade.easydblab.kernel.retry

import com.rustyrazorblade.easydblab.Constants
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * Tests for [RetryPolicies]: the attempts and the exceptions the provider-neutral policies retry.
 */
class RetryPoliciesTest {
    @Nested
    inner class NetworkRetryConfigTests {
        @Test
        fun `createNetworkRetryConfig should use correct max attempts from constants`() {
            val config = RetryPolicies.createNetworkRetryConfig<Unit>()

            assertThat(config.maxAttempts).isEqualTo(Constants.Retry.MAX_NETWORK_RETRIES)
        }

        @Test
        fun `createNetworkRetryConfig should retry on IOException`() {
            val config = RetryPolicies.createNetworkRetryConfig<Unit>()

            val ioException = IOException("Network error")

            assertThat(config.exceptionPredicate.test(ioException)).isTrue()
        }

        @Test
        fun `createNetworkRetryConfig should retry on RuntimeException`() {
            val config = RetryPolicies.createNetworkRetryConfig<Unit>()

            val runtimeException = RuntimeException("Transient failure")

            assertThat(config.exceptionPredicate.test(runtimeException)).isTrue()
        }
    }
}
