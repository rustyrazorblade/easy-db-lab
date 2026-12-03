package com.rustyrazorblade.easydblab.providers.docker

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.kernel.causeChain
import io.github.resilience4j.retry.RetryConfig

/**
 * The retry policy for building a Docker image.
 *
 * Under Docker's containerd image store, every image prune first deletes the content leases that
 * pulls and builds in progress hold, whatever the prune's filter. A build whose base is being
 * unpacked, or whose blobs are being written, at that moment fails, though nothing is wrong with it.
 * containerd reports it in one of these ways:
 * - "lease does not exist", when it next uses the lease.
 * - "failed to extract layer ... no such file or directory", when the prune already removed the
 *   extraction snapshot.
 * - "failed to export layer ... no such file or directory", when the prune removed the ingest file
 *   of a layer the build made before containerd renamed it into the content store.
 * - "failed commit on ref ... no such file or directory", the same ingest race on the image config.
 *
 * Testcontainers' JVM-hook reaper prunes images at each test
 * JVM's exit, so a parallel test run hits this. The policy retries only these failures; any other
 * build failure (a `RUN` step that exits non-zero, a base image that does not exist) would fail
 * the same way again.
 *
 * It is its own object, not a member of [DockerRetry], because it is the only Docker policy that
 * matches on the daemon's message rather than on an exception type.
 */
object DockerBuildRetry {
    /**
     * The daemon messages of a build that most likely ran into an image prune. Each entry lists
     * the fragments that must all appear in one error of the chain.
     */
    private val PRUNED_BUILD_SIGNATURES =
        listOf(
            listOf(Constants.Docker.LEASE_LOST_MESSAGE),
            listOf(
                Constants.Docker.LAYER_EXTRACT_FAILED_MESSAGE,
                Constants.Docker.PATH_MISSING_MESSAGE,
            ),
            listOf(
                Constants.Docker.LAYER_EXPORT_FAILED_MESSAGE,
                Constants.Docker.PATH_MISSING_MESSAGE,
            ),
            listOf(
                Constants.Docker.CONTENT_COMMIT_FAILED_MESSAGE,
                Constants.Docker.PATH_MISSING_MESSAGE,
            ),
        )

    /**
     * Three attempts with exponential backoff (1s, 2s), retrying only a build that lost its content
     * lease, its extraction snapshot or a blob's ingest file, which an image prune most likely caused.
     */
    fun <T> config(): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Retry.MAX_DOCKER_RETRIES)
            .intervalFunction { attemptCount ->
                Constants.Retry.EXPONENTIAL_BACKOFF_BASE_MS * (1L shl (attemptCount - 1))
            }.retryOnException(::isPrunedBuild)
            .build()

    /**
     * Whether the daemon's error, below the project [DockerException] that `Docker.buildImage`
     * wraps it in, matches one of [PRUNED_BUILD_SIGNATURES]. The wrapper is skipped because its
     * message holds the build's output, and a step that prints the phrase and then fails is the
     * step's own failure. An interrupted build is never retried, whatever its message says: the
     * thread was asked to stop.
     */
    private fun isPrunedBuild(throwable: Throwable): Boolean {
        val chain = throwable.causeChain()
        return chain.none { it is InterruptedException } &&
            chain
                .dropWhile { it is DockerException }
                .any { it.matchesPrunedBuild() }
    }

    /** Whether this error's own message holds every fragment of one of [PRUNED_BUILD_SIGNATURES]. */
    private fun Throwable.matchesPrunedBuild(): Boolean {
        val text = message.orEmpty()
        return PRUNED_BUILD_SIGNATURES.any { signature -> signature.all { it in text } }
    }
}
