package com.rustyrazorblade.easydblab.providers.docker

import com.github.dockerjava.api.exception.InternalServerErrorException
import com.github.dockerjava.api.exception.NotFoundException
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.docker.DockerException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * Tests for [DockerRetry]: the attempts and the exceptions the container retry policy retries.
 */
class DockerRetryTest {
    @Nested
    inner class DockerRetryConfigTests {
        @Test
        fun `createDockerRetryConfig should use correct max attempts from constants`() {
            val config = DockerRetry.createDockerRetryConfig<Unit>()

            assertThat(config.maxAttempts).isEqualTo(Constants.Retry.MAX_DOCKER_RETRIES)
        }

        @Test
        fun `createDockerRetryConfig should retry on IOException`() {
            val config = DockerRetry.createDockerRetryConfig<Unit>()

            val ioException = IOException("Connection refused")

            assertThat(config.exceptionPredicate.test(ioException)).isTrue()
        }

        @Test
        fun `createDockerRetryConfig should retry on DockerException`() {
            val config = DockerRetry.createDockerRetryConfig<Unit>()

            val dockerException = DockerException("Container error", RuntimeException("cause"))

            assertThat(config.exceptionPredicate.test(dockerException)).isTrue()
        }

        /** A 404 means the container does not exist; no retry makes it appear. */
        @Test
        fun `createDockerRetryConfig does not retry a docker-java NotFoundException`() {
            val config = DockerRetry.createDockerRetryConfig<Unit>()

            assertThat(config.exceptionPredicate.test(NotFoundException("No such container: c1"))).isFalse()
            assertThat(config.exceptionPredicate.test(InternalServerErrorException("daemon busy"))).isTrue()
        }

        @Test
        fun `createDockerRetryConfig should not retry on other exceptions`() {
            val config = DockerRetry.createDockerRetryConfig<Unit>()

            val exception = IllegalArgumentException("Invalid argument")

            assertThat(config.exceptionPredicate.test(exception)).isFalse()
        }
    }
}
