package com.rustyrazorblade.easydblab.services.profilereads.pyroscope

import com.rustyrazorblade.easydblab.services.ProfileSeries
import com.rustyrazorblade.easydblab.services.Profiler
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The body of `POST /querier.v1.QuerierService/Series` (Connect, JSON) as Pyroscope 2.3.1 sends it:
 * `{"labelsSet":[{"labels":[{"name":..,"value":..}]}]}`. An empty answer is `{}`, so the list
 * defaults to empty. A label a set lacks is absent from it, never an empty value. The answer holds
 * no 64-bit field, so it needs no number-or-string reader.
 */
@Serializable
data class PyroscopeSeriesResponse(
    val labelsSet: List<LabelSet> = emptyList(),
) {
    /** One distinct label set. */
    @Serializable
    data class LabelSet(
        val labels: List<Label> = emptyList(),
    )

    /** One label of a set. */
    @Serializable
    data class Label(
        val name: String,
        val value: String = "",
    )

    /**
     * Each set as a [ProfileSeries]. An empty value reads as absent, as Prometheus reads it.
     *
     * @throws IllegalArgumentException when a set has no profile type, which Pyroscope always writes.
     */
    fun toSeries(): List<ProfileSeries> =
        labelsSet.map { set ->
            val values = set.labels.filter { it.value.isNotEmpty() }.associate { it.name to it.value }
            val type =
                requireNotNull(values[PyroscopeSelector.TYPE_LABEL]) {
                    "A series label set has no ${PyroscopeSelector.TYPE_LABEL}: $values"
                }
            ProfileSeries(
                service = values[PyroscopeSelector.SERVICE_LABEL],
                host = values[PyroscopeSelector.HOST_LABEL],
                profiler = values[PyroscopeSelector.PROFILER_LABEL]?.let(::Profiler),
                kind = PyroscopeTypes.kindOf(type),
                nativeType = type,
            )
        }

    /** Reads a Series body. */
    companion object {
        /**
         * [body] as a Series answer.
         *
         * @throws IllegalArgumentException when [body] is not one.
         */
        fun parse(body: String): PyroscopeSeriesResponse = PyroscopeJson.decodeFromString(serializer(), body)
    }
}

/**
 * Connect's error body, `{"code":"invalid_argument","message":"..."}`, which Pyroscope sends with
 * every refused request.
 */
@Serializable
data class ConnectError(
    val code: String = "",
    val message: String = "",
) {
    /** Reads a failed response body. */
    companion object {
        /** The message of [body] when it is a Connect error, else null. */
        fun messageOf(body: String): String? =
            try {
                PyroscopeJson.decodeFromString(serializer(), body).message.ifBlank { null }
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}

/** The decoder of Pyroscope's protojson: a field this tool does not read is skipped. */
internal val PyroscopeJson: Json = Json { ignoreUnknownKeys = true }
