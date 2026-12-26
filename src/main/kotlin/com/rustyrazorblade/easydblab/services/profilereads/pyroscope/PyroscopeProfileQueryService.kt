package com.rustyrazorblade.easydblab.services.profilereads.pyroscope

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.BackendCall
import com.rustyrazorblade.easydblab.services.ObservabilityHttp
import com.rustyrazorblade.easydblab.services.ProfileCriteria
import com.rustyrazorblade.easydblab.services.ProfileQueryService
import com.rustyrazorblade.easydblab.services.ProfileSeries
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant

private val log = KotlinLogging.logger {}

/**
 * [ProfileQueryService] over Pyroscope's Connect query API on the control node, through
 * [ObservabilityHttp] (control node, tunnel, tenant header).
 *
 * A filter is rendered by [PyroscopeSelector] and its type IDs read by [PyroscopeTypes]. `start` is
 * rounded down and `end` up to whole epoch milliseconds, the unit Pyroscope takes, so the read
 * covers the whole window. Every failure is a `BackendReadException` that names Pyroscope and the
 * selector sent, with Connect's own message (`{"code","message"}`) when it refused the request and
 * the parse reason when the answer was not a Series body. Each read logs its time and answer size
 * at debug.
 */
class PyroscopeProfileQueryService(
    http: ObservabilityHttp,
) : ProfileQueryService {
    private val call =
        BackendCall(
            http,
            BACKEND,
            Constants.ProfilingQuery.BACKEND_READ,
            Constants.K8s.PYROSCOPE_PORT,
            ConnectError::messageOf,
            detailedFailures = true,
        )

    /**
     * One `Series` read of the label sets that hold [SERIES_LABELS], for the profiles [criteria]
     * selects over [window]. Pyroscope returns each distinct set once.
     */
    override fun series(
        criteria: ProfileCriteria.Filter,
        window: TimeWindow,
        timeout: Duration,
    ): Result<List<ProfileSeries>> {
        val selector = PyroscopeSelector.of(criteria)
        val body =
            Json.encodeToString(
                SeriesRequest.serializer(),
                SeriesRequest(
                    matchers = listOf(selector),
                    labelNames = SERIES_LABELS,
                    start = millisRoundedDown(window.start),
                    end = millisRoundedUp(window.end),
                ),
            )
        log.debug { "Reading Pyroscope series: $body" }
        val started = System.nanoTime()
        return call
            .post(SERIES_PATH, body, timeout, selector) { answer ->
                log.debug { "Pyroscope series answer: ${answer.encodeToByteArray().size} bytes" }
                PyroscopeSeriesResponse.parse(answer).toSeries()
            }.also { result ->
                log.debug {
                    val elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis()
                    "Pyroscope series read took $elapsed ms: ${if (result.isSuccess) "ok" else "failed"}"
                }
            }
    }

    /** The body of a `Series` request. */
    @Serializable
    private data class SeriesRequest(
        val matchers: List<String>,
        val labelNames: List<String>,
        val start: Long,
        val end: Long,
    )

    /** [instant] in whole epoch milliseconds, rounded down. */
    private fun millisRoundedDown(instant: Instant): Long = instant.toEpochMilli()

    /** [instant] in whole epoch milliseconds, rounded up. */
    private fun millisRoundedUp(instant: Instant): Long =
        if (instant.nano % Constants.Time.NANOS_PER_MILLI == 0L) instant.toEpochMilli() else instant.toEpochMilli() + 1

    private companion object {
        const val BACKEND = "Pyroscope"
        const val SERIES_PATH = "/querier.v1.QuerierService/Series"
        val SERIES_LABELS =
            listOf(
                PyroscopeSelector.SERVICE_LABEL,
                PyroscopeSelector.HOST_LABEL,
                PyroscopeSelector.PROFILER_LABEL,
                PyroscopeSelector.TYPE_LABEL,
            )
    }
}
