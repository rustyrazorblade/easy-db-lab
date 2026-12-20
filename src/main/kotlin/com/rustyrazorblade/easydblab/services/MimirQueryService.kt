package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.math.BigDecimal
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant

private val log = KotlinLogging.logger {}

/** The body of a Prometheus HTTP API instant query response, as Mimir returns it. */
@Serializable
data class PromQueryResponse(
    val status: String,
    val data: PromQueryData? = null,
    val error: String? = null,
    val errorType: String? = null,
)

/** The `data` of a [PromQueryResponse]. */
@Serializable
data class PromQueryData(
    val resultType: String,
    val result: List<PromQueryResult>,
)

/** One series of an instant query: its labels and its `[timestamp, value]` pair. */
@Serializable
data class PromQueryResult(
    val metric: Map<String, String> = emptyMap(),
    val value: List<JsonElement> = emptyList(),
) {
    /** The sample's value, or null when it is missing, NaN or infinite. The API sends it as a string. */
    fun numericValue(): Double? =
        value
            .getOrNull(1)
            ?.let { element ->
                val str = element.toString().trim('"')
                if (str == "NaN" || str == "+Inf" || str == "-Inf") null else str.toDoubleOrNull()
            }
}

/**
 * Why Mimir did not answer a query with a result, kept typed so a caller can name the HTTP
 * [status] and the first line of the body ([firstLine]) in its own words. The message stays the
 * one `metrics stream` prints. It is an [IllegalStateException], as the failure was before it had
 * a type.
 */
sealed class MimirQueryException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause) {
    /** The HTTP status Mimir answered. */
    abstract val status: Int

    /** The first line of Mimir's body. */
    abstract val firstLine: String

    /**
     * Mimir refused the query: a status other than 200, or a 200 whose body says `error`.
     * [errorType] is the Prometheus API's error type (`timeout`, `bad_data`, ...) when the body names one.
     */
    class Refused(
        override val status: Int,
        val errorType: String?,
        override val firstLine: String,
        message: String,
    ) : MimirQueryException(message)

    /** Mimir answered [status] with a body that is not a query result. */
    class Unreadable(
        override val status: Int,
        override val firstLine: String,
        cause: Throwable,
    ) : MimirQueryException("Mimir answered status $status with a body that is not a query result: $firstLine", cause)
}

/**
 * Runs PromQL instant queries against the cluster's Mimir, in the cluster's tenant.
 *
 * Under decision D1 each Mimir holds only its own cluster's series, but callers still scope their
 * queries to the cluster, so a query means the same thing wherever it runs.
 */
interface MimirQueryService {
    /**
     * Runs [promql] as an instant query and returns each series, or the failure: a
     * [MimirQueryException] when Mimir answered without a result, else the request's own failure.
     * It is evaluated at [at] when given, else now, and waits up to [timeout] for Mimir.
     */
    fun query(
        promql: String,
        at: Instant? = null,
        timeout: Duration = ObservabilityHttp.DEFAULT_TIMEOUT,
    ): Result<List<PromQueryResult>>

    /**
     * The exemplars Mimir holds for the series [selector] matches between the window's ends
     * (`/api/v1/query_exemplars`), one [ExemplarSeries] per series that has any, or the failure as
     * [query] reports it. Exemplars live only in the ingesters' memory, so an old window has none.
     */
    fun exemplars(
        selector: PromSelector,
        window: TimeWindow,
        timeout: Duration = ObservabilityHttp.DEFAULT_TIMEOUT,
    ): Result<List<ExemplarSeries>>
}

/** One series' exemplars from Mimir: the series' [labels] and its [exemplars], in Mimir's order. */
data class ExemplarSeries(
    val labels: Map<String, String>,
    val exemplars: List<Exemplar>,
)

/**
 * One exemplar: the sampled span's [traceId] (32 lowercase hex digits; an exemplar with no
 * `trace_id` label is dropped when parsed), its [value] in the series' unit, and its [time].
 */
data class Exemplar(
    val traceId: String,
    val value: Double,
    val time: Instant,
)

/** [MimirQueryService] over [ObservabilityHttp] (control node, tunnel, tenant header). */
class DefaultMimirQueryService(
    private val http: ObservabilityHttp,
) : MimirQueryService {
    private val json = Json { ignoreUnknownKeys = true }

    override fun query(
        promql: String,
        at: Instant?,
        timeout: Duration,
    ): Result<List<PromQueryResult>> =
        runCatching {
            log.debug { "PromQL query: $promql" }
            val encoded = URLEncoder.encode(promql, StandardCharsets.UTF_8)
            val time = at?.let { "&time=${epochSeconds(it)}" }.orEmpty()
            val response = http.get(Constants.K8s.MIMIR_HTTP_PORT, "$QUERY_PATH?query=$encoded$time", timeout)
            val firstLine =
                response.body
                    .lineSequence()
                    .first()
                    .ifBlank { Constants.Tracing.EMPTY_BODY }
            if (response.code != Constants.HttpStatus.OK) {
                throw MimirQueryException.Refused(
                    response.code,
                    errorTypeOf(response.body),
                    firstLine,
                    "Mimir query failed with status ${response.code}: ${response.body}",
                )
            }
            val parsed =
                try {
                    json.decodeFromString<PromQueryResponse>(response.body)
                } catch (e: IllegalArgumentException) {
                    throw MimirQueryException.Unreadable(response.code, firstLine, e)
                }
            if (parsed.status != "success") {
                throw MimirQueryException.Refused(
                    response.code,
                    parsed.errorType,
                    firstLine,
                    "Mimir query error: ${parsed.errorType}: ${parsed.error}",
                )
            }
            parsed.data?.result.orEmpty()
        }

    override fun exemplars(
        selector: PromSelector,
        window: TimeWindow,
        timeout: Duration,
    ): Result<List<ExemplarSeries>> = TODO("task 1.2 of tracing-aggregate (#1356)")

    /** The Prometheus API error type an error [body] names, or null when the body is not an API answer. */
    private fun errorTypeOf(body: String): String? = runCatching { json.decodeFromString<PromQueryResponse>(body).errorType }.getOrNull()

    /** [instant] as epoch seconds with millisecond precision, the form the Prometheus API takes. */
    private fun epochSeconds(instant: Instant): String = BigDecimal.valueOf(instant.toEpochMilli(), MILLIS_SCALE).toPlainString()

    private companion object {
        const val MILLIS_SCALE = 3

        /** Mimir serves the Prometheus HTTP API under `/prometheus`. */
        const val QUERY_PATH = "/prometheus/api/v1/query"
    }
}
