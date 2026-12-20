package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.services.ObservabilityHttp
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchException
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant

private val log = KotlinLogging.logger {}

/**
 * [TraceQueryService] over Tempo's `/api/search`, through [ObservabilityHttp] (control node,
 * tunnel, tenant header).
 *
 * A filter is rendered by [TraceQl]; a native query is sent as typed. `start` is rounded down and
 * `end` up to whole seconds, the unit Tempo takes, so a window shorter than a second still has
 * two different ends. A window that starts in the current second or later holds no searchable
 * trace yet and is answered empty without asking Tempo: Tempo moves an end past now back to now,
 * so it would see that window as `start == end` and refuse it, or, with the start in the future,
 * replace the start with its own default lookback and return traces outside the window. Each
 * search waits the request's timeout, by default [Constants.Tracing.SEARCH_TIMEOUT], longer than
 * Tempo's own search timeouts, so a long scan normally ends with Tempo's answer. Every failure
 * is a [TraceSearchException] that names Tempo: a timeout, an error status (with the query
 * sent), a 200 body that is not a search result, or a connection that failed.
 */
class TempoTraceQueryService(
    private val http: ObservabilityHttp,
    private val clock: Clock,
) : TraceQueryService {
    override fun search(request: TraceSearchRequest): Result<TraceSearchResult> =
        when {
            request.window.startsInOrAfterSecondOf(clock.instant()) ->
                Result.success(TraceSearchResult(traces = emptyList(), inspectedBytes = null))
            else -> ask(request)
        }

    /**
     * Renders the query outside the failure handling, so a rendering error is not shown as a
     * Tempo failure. An [InterruptedIOException] other than a timeout is the user stopping the
     * command: it is not a result, so it propagates with the thread's interrupt flag set.
     */
    private fun ask(request: TraceSearchRequest): Result<TraceSearchResult> {
        val query =
            when (val criteria = request.criteria) {
                is TraceCriteria.Filter -> TraceQl.render(criteria, request.order)
                is TraceCriteria.Native -> criteria.query
            }
        log.debug { "Searching Tempo: $query" }
        return try {
            Result.success(fetch(request, query))
        } catch (e: InterruptedIOException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: TraceSearchException) {
            Result.failure(e)
        }
    }

    private fun fetch(
        request: TraceSearchRequest,
        query: String,
    ): TraceSearchResult {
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
                http.get(Constants.K8s.TEMPO_PORT, "$SEARCH_PATH?$params", request.timeout)
            } catch (e: SocketTimeoutException) {
                throw TraceSearchException.TimedOut(BACKEND, e)
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                throw TraceSearchException.Unreachable(BACKEND, e)
            }
        val firstLine = response.body.lineSequence().first()
        return when (response.code) {
            Constants.HttpStatus.OK -> parse(response.body, firstLine)
            Constants.HttpStatus.GATEWAY_TIMEOUT -> throw TraceSearchException.TimedOut(BACKEND)
            else -> throw TraceSearchException.BackendError(BACKEND, response.code, firstLine, query)
        }
    }

    /**
     * A 200 [body] as a result; one that is not a search result names Tempo and its first line. A
     * malformed body is a `SerializationException` and a malformed number a `NumberFormatException`,
     * both an [IllegalArgumentException].
     */
    private fun parse(
        body: String,
        firstLine: String,
    ): TraceSearchResult =
        try {
            TempoSearchResponse.parse(body).toResult()
        } catch (e: IllegalArgumentException) {
            throw TraceSearchException.BadResponse(BACKEND, Constants.HttpStatus.OK, firstLine, e)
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
