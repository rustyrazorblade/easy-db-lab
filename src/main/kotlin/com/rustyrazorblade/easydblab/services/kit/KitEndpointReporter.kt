package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitEndpointAddresses
import com.rustyrazorblade.easydblab.services.KitEndpointHost
import io.github.oshai.kotlinlogging.KotlinLogging

/** Tells the user where to connect to a kit that has started. */
class KitEndpointReporter(
    private val endpointHost: KitEndpointHost,
    private val eventBus: EventBus,
) {
    /**
     * Reports every declared endpoint at the private IP of each node that serves it, and each
     * endpoint served by one pod that no pod serves yet, with the reason. The kit has already
     * started, so neither an endpoint not yet served nor a failure to report turns the start into
     * a failure; the latter is logged.
     */
    fun report(
        request: KitPhaseRequest,
        config: KitConfig,
    ) {
        val kitName = request.kit.name
        runCatchingException {
            val report = KitEndpointAddresses.resolve(config, kitName, request.state.hosts, endpointHost)
            if (report.resolved.isNotEmpty() || report.unresolved.isNotEmpty()) {
                eventBus.emit(
                    Event.Kit.EndpointsAvailable(
                        kit = kitName,
                        endpoints = report.resolved.map { KitEndpointAddresses.toEndpointAddress(it) },
                        unserved = report.unresolved.map { KitEndpointAddresses.toUnservedEndpoint(it) },
                    ),
                )
            }
        }.onFailure { e -> log.warn(e) { "Failed to report endpoints for $kitName" } }
    }

    private companion object {
        private val log = KotlinLogging.logger {}
    }
}
