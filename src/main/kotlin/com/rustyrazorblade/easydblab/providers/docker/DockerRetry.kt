package com.rustyrazorblade.easydblab.providers.docker

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.providers.docker.DockerException
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.RetryConfig
import java.io.IOException

/**
 * The retry policy for running a Docker container: start, inspect and remove.
 *
 * It lives beside the Docker client, not in `kernel/retry`, because it matches docker-java's
 * exception types and the project [DockerException]. Building an image has its own policy,
 * [DockerBuildRetry].
 */
object DockerRetry {
    private val log = KotlinLogging.logger {}

    /**
     * Creates retry configuration for Docker operations.
     *
     * Docker operations (start, inspect, remove containers):
     * - Standard retry count (3 attempts)
     * - Retries on IOException (network/socket issues). docker-java's HTTP transport wraps a socket
     *   error in a bare RuntimeException; callers unwrap it (see ContainerExecutor) and run the
     *   call with resilience4j's checked decorators, which are the only ones that see an IOException
     * - Retries on DockerException (API errors), except docker-java's 404 NotFoundException: the
     *   container or image does not exist, and no retry makes it appear
     * - Fails fast on everything else
     *
     * Exponential backoff: 1s, 2s, 4s
     *
     * @return RetryConfig configured for Docker operations
     */
    fun <T> createDockerRetryConfig(): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Retry.MAX_DOCKER_RETRIES)
            .intervalFunction { attemptCount ->
                // Exponential backoff: 1s, 2s, 4s
                Constants.Retry.EXPONENTIAL_BACKOFF_BASE_MS * (1L shl (attemptCount - 1))
            }.retryOnException { throwable ->
                when (throwable) {
                    is IOException -> {
                        log.warn { "IO error during Docker operation - will retry: ${throwable.message}" }
                        true
                    }
                    is DockerException -> {
                        log.warn { "Docker error - will retry: ${throwable.message}" }
                        true
                    }
                    // A 404: the container or image does not exist, and no retry makes it appear.
                    is com.github.dockerjava.api.exception.NotFoundException -> false
                    is com.github.dockerjava.api.exception.DockerException -> {
                        log.warn { "Docker API error - will retry: ${throwable.message}" }
                        true
                    }
                    else -> false
                }
            }.build()
}
