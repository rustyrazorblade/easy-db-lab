package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.services.WorkloadLifecycle

/**
 * What a kit that no longer runs leaves behind: its `runningKits` entry, the other kits' post-stop
 * hooks and its metrics registration.
 */
class KitReleaser(
    private val lifecycle: WorkloadLifecycle,
    private val metricsRegistrar: KitMetricsRegistrar,
) {
    /**
     * Records that [kit] no longer runs: drops it from `runningKits`, fires the other running
     * kits' post-stop hooks, and deregisters its metrics, which also resyncs the OTel collector.
     */
    fun release(
        kit: KitDirectory,
        controlHost: ClusterHost,
    ) {
        lifecycle.stopped(kit.name)
        metricsRegistrar.deregister(kit, controlHost)
    }
}
