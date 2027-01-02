package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitMetrics
import com.rustyrazorblade.easydblab.services.MetricsRegistryService
import com.rustyrazorblade.easydblab.services.withKitName
import io.github.oshai.kotlinlogging.KotlinLogging

/**
 * Registers a started kit's scrape targets with the OTel collector, and removes them when the kit
 * stops.
 */
class KitMetricsRegistrar(
    private val metricsRegistryService: MetricsRegistryService,
    private val eventBus: EventBus,
) {
    /**
     * Writes the kit's scrape ConfigMaps. Returns false, after reporting the failure, when they
     * could not be written; a kit with no scrape targets has nothing to register.
     */
    fun register(
        request: KitPhaseRequest,
        config: KitConfig,
        controlHost: ClusterHost,
    ): Boolean {
        val kitName = request.kit.name
        val metricsPortOverride = request.kit.resolvedArgs()["METRICS_PORT"]?.toIntOrNull()
        // A METRICS_PORT override is an instance's own metrics NodePort, so it only
        // applies to a static localhost job; a pod-discovered target keeps its container
        // port. Its pod-selector names this instance through ${KIT_NAME}.
        val scrapeTargets =
            config.metrics.filterIsInstance<KitMetrics.Scrape>().map { target ->
                when {
                    target.podSelector.isNotBlank() ->
                        target.copy(podSelector = withKitName(target.podSelector, kitName))
                    metricsPortOverride != null -> target.copy(port = metricsPortOverride)
                    else -> target
                }
            }
        if (scrapeTargets.isEmpty()) return true
        return metricsRegistryService
            .register(controlHost = controlHost, kitName = kitName, targets = scrapeTargets)
            .onFailure { e ->
                log.debug(e) { "Failed to register metrics for $kitName" }
                eventBus.emit(Event.Kit.MetricsRegistrationFailed(kit = kitName, reason = e.message ?: e.javaClass.simpleName))
            }.isSuccess
    }

    /** Deletes the kit's scrape ConfigMaps, which also resyncs the OTel collector; a failure is logged. */
    fun deregister(
        kit: KitDirectory,
        controlHost: ClusterHost,
    ) {
        metricsRegistryService
            .deregister(controlHost = controlHost, kitName = kit.name)
            .onFailure { e -> log.warn(e) { "Failed to deregister metrics for ${kit.name}" } }
    }

    private companion object {
        private val log = KotlinLogging.logger {}
    }
}
