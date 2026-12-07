package com.rustyrazorblade.easydblab.kernel.retry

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

        @Test
        fun `createNetworkRetryConfig should not retry a checked exception that is not an IOException`() {
            val config = RetryPolicies.createNetworkRetryConfig<Unit>()

            assertThat(config.exceptionPredicate.test(Exception("checked, not IO"))).isFalse()
        }
    }
}
