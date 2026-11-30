package com.rustyrazorblade.easydblab.services

/**
 * The flush of Loki and Mimir that `down` runs before any infrastructure is torn down.
 *
 * These timeouts live here, next to `TeardownFlushService` and the flush helpers that wait on
 * them, not in the root `Constants`.
 */
object TeardownFlushConstants {
    /** A backend's synchronous `/ingester/shutdown` may take this long to flush everything. */
    const val SHUTDOWN_TIMEOUT_SECONDS = 600L

    /** A backend's pod may take this long to go once scaled to 0; its grace period is 600s. */
    const val SCALE_DOWN_TIMEOUT_SECONDS = 660L

    /** How often a wait on a backend's pods looks again. */
    const val POLL_INTERVAL_SECONDS = 5L

    /** The OTel collector's pods may take this long to go once its DaemonSet is deleted. */
    const val SENDERS_STOP_TIMEOUT_SECONDS = 120L

    /** Tempo may take this long to hold no live trace and to upload every local block. */
    const val TEMPO_DRAIN_TIMEOUT_SECONDS = 300L

    /** The least time between the two readings of Tempo's created-traces counter that must agree. */
    const val TEMPO_STABLE_READING_GAP_SECONDS = 2L
}
