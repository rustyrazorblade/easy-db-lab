package com.rustyrazorblade.easydblab.commands.profiling.json

import com.rustyrazorblade.easydblab.commands.profiling.ServiceProfiles
import com.rustyrazorblade.easydblab.commands.readout.WindowJson
import com.rustyrazorblade.easydblab.commands.readout.readoutJson
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import kotlinx.serialization.Serializable

/**
 * What `profiling services --json` prints: the `profiling.services.v1` schema documented in
 * `docs/reference/profiling-commands.md`. It is our own shape, so a script that reads it does not
 * break when the profile backend changes. Every host and every native type ID is present, not only
 * what the text shows; a changed field is a new schema version.
 */
@Serializable
data class ServicesJson(
    val schema: String,
    val window: WindowJson,
    val services: List<ServiceJson>,
) {
    /** This object as the pretty-printed JSON the command prints. */
    fun encode(): String = readoutJson.encodeToString(serializer(), this)

    /**
     * One service: [service] as stored (null for profiles with none), every host, the profilers,
     * the short types, and every backend type ID.
     */
    @Serializable
    data class ServiceJson(
        val service: String?,
        val hosts: List<String>,
        val profilers: List<String>,
        val types: List<String>,
        val nativeTypes: List<String>,
    )

    /** Builds the JSON of a service list. */
    companion object {
        /** The [services] that sent profiles over [window]. */
        fun of(
            window: TimeWindow,
            services: List<ServiceProfiles>,
        ): ServicesJson =
            ServicesJson(
                schema = Constants.ProfilingQuery.SERVICES_JSON_SCHEMA,
                window = WindowJson.of(window),
                services =
                    services.map {
                        ServiceJson(it.service, it.hosts, it.profilers, it.kinds.map { kind -> kind.shortName }, it.nativeTypes)
                    },
            )
    }
}
