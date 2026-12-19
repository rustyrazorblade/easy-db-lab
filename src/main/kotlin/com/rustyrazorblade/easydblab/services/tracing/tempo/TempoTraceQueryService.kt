package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.services.ObservabilityHttp
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import io.github.oshai.kotlinlogging.KotlinLogging
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.http.HttpTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Instant

private val log = KotlinLogging.logger {}

/**
 * [TraceQueryService] over Tempo's `/api/search`, through [ObservabilityHttp] (control node,
 * tunnel, tenant header).
 *
 * A filter is rendered by [TraceQl]; a native query is sent as typed. `start` is rounded down and
 * `end` up to whole seconds, the unit Tempo takes, so a window shorter than a second still has
 * two different ends. Each search waits [Constants.Tracing.SEARCH_TIMEOUT], longer than Tempo's
 * own search timeouts, so a long scan normally ends with Tempo's answer.
 */
class TempoTraceQueryService(
    private val http: ObservabilityHttp,
) : TraceQueryService {
    override fun search(request: TraceSearchRequest): Result<TraceSearchResult> =
        runCatching {
            val query =
                when (val criteria = request.criteria) {
                    is TraceCriteria.Filter -> TraceQl.render(criteria, request.order)
                    is TraceCriteria.Native -> criteria.query
                }
            log.info { "Searching Tempo: $query" }
            val params =
                listOf(
                    "q" to query,
                    "start" to secondsRoundedDown(request.window.start).toString(),
                    "end" to secondsRoundedUp(request.window.end).toString(),
                    "limit" to request.limit.toString(),
                    "spss" to Constants.Tracing.SPANS_PER_SPANSET.toString(),
                ).joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, StandardCharsets.UTF_8)}" }
            val response =
                try {
                    http.get(Constants.K8s.TEMPO_PORT, "$SEARCH_PATH?$params", Constants.Tracing.SEARCH_TIMEOUT)
                } catch (e: SocketTimeoutException) {
                    throw TraceSearchException.TimedOut(BACKEND, e)
                } catch (e: HttpTimeoutException) {
                    throw TraceSearchException.TimedOut(BACKEND, e)
                }
            when (response.code) {
                Constants.HttpStatus.OK -> TempoSearchResponse.parse(response.body).toResult()
                Constants.HttpStatus.GATEWAY_TIMEOUT -> throw TraceSearchException.TimedOut(BACKEND)
                else -> throw TraceSearchException.BackendError(BACKEND, response.code, response.body.lineSequence().first())
            }
        }

    /** [instant] in whole epoch seconds, rounded down. */
    private fun secondsRoundedDown(instant: Instant): Long = instant.epochSecond

    /** [instant] in whole epoch seconds, rounded up. */
    private fun secondsRoundedUp(instant: Instant): Long = if (instant.nano == 0) instant.epochSecond else instant.epochSecond + 1

    private companion object {
        const val BACKEND = "Tempo"
        const val SEARCH_PATH = "/api/search"
    }
}
