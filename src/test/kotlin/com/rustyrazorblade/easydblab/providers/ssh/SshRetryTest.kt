package com.rustyrazorblade.easydblab.providers.ssh

import com.rustyrazorblade.easydblab.Constants
import io.github.resilience4j.core.functions.Either
import org.apache.sshd.common.SshException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * Tests for [SshRetry]: the attempts, the fixed interval and the exceptions the SSH connection policy retries.
 */
class SshRetryTest {
    @Nested
    inner class SshConnectionRetryConfigTests {
        @Test
        fun `createSshConnectionRetryConfig should use correct max attempts from constants`() {
            val config = SshRetry.createSshConnectionRetryConfig()

            assertThat(config.maxAttempts).isEqualTo(Constants.Retry.MAX_SSH_CONNECTION_RETRIES)
        }

        @Test
        fun `createSshConnectionRetryConfig should retry on SshException`() {
            val config = SshRetry.createSshConnectionRetryConfig()

            val sshException = SshException("Connection refused")

            assertThat(config.exceptionPredicate.test(sshException)).isTrue()
        }

        @Test
        fun `createSshConnectionRetryConfig fails fast on an IOException that is not an ssh connection failure`() {
            val config = SshRetry.createSshConnectionRetryConfig()

            val ioException = IOException("No such file")

            assertThat(config.exceptionPredicate.test(ioException)).isFalse()
        }

        @Test
        fun `createSshConnectionRetryConfig should not retry on other exceptions`() {
            val config = SshRetry.createSshConnectionRetryConfig()

            val exception = IllegalStateException("Invalid state")

            assertThat(config.exceptionPredicate.test(exception)).isFalse()
        }

        @Test
        fun `createSshConnectionRetryConfig should use fixed interval delay`() {
            val config = SshRetry.createSshConnectionRetryConfig()

            // The interval function should return the same value for all attempts
            val intervalFunction = config.getIntervalBiFunction<Unit>()
            val ignored = Either.right<Throwable, Unit>(Unit)
            val delay1 = intervalFunction.apply(1, ignored)
            val delay2 = intervalFunction.apply(2, ignored)
            val delay3 = intervalFunction.apply(3, ignored)

            assertThat(delay1).isEqualTo(Constants.Retry.SSH_CONNECTION_RETRY_DELAY_MS)
            assertThat(delay2).isEqualTo(Constants.Retry.SSH_CONNECTION_RETRY_DELAY_MS)
            assertThat(delay3).isEqualTo(Constants.Retry.SSH_CONNECTION_RETRY_DELAY_MS)
        }
    }
}
