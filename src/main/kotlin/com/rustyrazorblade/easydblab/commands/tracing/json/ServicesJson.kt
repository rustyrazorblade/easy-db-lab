package com.rustyrazorblade.easydblab.commands.tracing.json

import com.rustyrazorblade.easydblab.commands.readout.WindowJson
import com.rustyrazorblade.easydblab.commands.readout.readoutJson
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.tracing.ServiceSpans
import kotlinx.serialization.Serializable

/**
 * What `tracing services --json` prints: the `tracing.services.v1` schema documented in
 * `docs/reference/commands.md`. It is our own shape, so a script that reads it does not break when
 * the metrics backend changes. Every operation of every listed service is present; a changed field
 * is a new schema version.
 */
@Serializable
data class ServicesJson(
    val schema: String,
    val window: WindowJson,
    val services: List<ServiceJson>,
) {
    /** This object as the pretty-printed JSON the command prints. */
    fun encode(): String = readoutJson.encodeToString(serializer(), this)

    /** One service: the spans it sent and every operation, busiest first. */
    @Serializable
    data class ServiceJson(
        val service: String,
        val spanCount: Long,
        val operations: List<OperationJson>,
    )

    /** One operation (span name) of a service and the spans it sent. */
    @Serializable
    data class OperationJson(
        val operation: String,
        val spanCount: Long,
    )

    /** Builds the JSON of a service list. */
    companion object {
        /** The [services] that sent spans over [window]. */
        fun of(
            window: TimeWindow,
            services: List<ServiceSpans>,
        ): ServicesJson =
            ServicesJson(
                schema = Constants.Tracing.SERVICES_JSON_SCHEMA,
                window = WindowJson.of(window),
                services =
                    services.map { service ->
                        ServiceJson(
                            service.service,
                            service.spanCount,
                            service.operations.map { OperationJson(it.operation, it.spanCount) },
                        )
                    },
            )
    }
}
