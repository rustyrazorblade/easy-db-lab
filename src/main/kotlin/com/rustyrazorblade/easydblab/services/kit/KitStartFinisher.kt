package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.WorkloadLifecycle

/**
 * What a successful kit `start` does next: records the kit as running and fires the post-start
 * hooks, registers its metrics, installs its dashboards and reports its endpoints.
 */
class KitStartFinisher(
    private val lifecycle: WorkloadLifecycle,
    private val metricsRegistrar: KitMetricsRegistrar,
    private val dashboardInstaller: KitDashboardInstaller,
    private val endpointReporter: KitEndpointReporter,
) {
    /**
     * Finishes [request]'s start. Metrics and dashboards both run even when the other fails, so
     * one start reports every failure, and the endpoints are always reported. Returns false when
     * the metrics or a dashboard did not reach the cluster.
     */
    fun finish(
        request: KitPhaseRequest,
        config: KitConfig,
        controlHost: ClusterHost,
    ): Boolean {
        lifecycle.started(request.kit.name)
        val metricsRegistered = metricsRegistrar.register(request, config, controlHost)
        val dashboardsInstalled = dashboardInstaller.install(request, config, controlHost)
        endpointReporter.report(request, config)
        return metricsRegistered && dashboardsInstalled
    }
}
