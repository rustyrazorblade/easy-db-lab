package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.ObservabilityHttp
import com.rustyrazorblade.easydblab.services.ObservabilityResponse
import com.rustyrazorblade.easydblab.services.SpanRecord
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceDetail
import com.rustyrazorblade.easydblab.services.TraceLookup
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant

private val log = KotlinLogging.logger {}

/**
 * [TraceQueryService] over Tempo's `/api/search` and `/api/v2/traces/<id>`, through
 * [ObservabilityHttp] (control node, tunnel, tenant header).
 *
 * A filter is rendered by [TraceQl]; a native query is sent as typed. `start` is rounded down and
 * `end` up to whole seconds, the unit Tempo takes, so a window shorter than a second still has
 * two different ends. A window that starts in the current second or later holds no searchable
 * trace yet and is answered empty without asking Tempo: Tempo moves an end past now back to now,
 * so it would see that window as `start == end` and refuse it, or, with the start in the future,
 * replace the start with its own default lookback and return traces outside the window. Each
 * search waits the request's timeout, by default [Constants.Tracing.SEARCH_TIMEOUT], and each
 * trace lookup waits [Constants.Tracing.SEARCH_TIMEOUT], longer than Tempo's own search timeouts,
 * so a long scan normally ends with Tempo's answer. Every failure is a [BackendReadException] that
 * names Tempo: a timeout, an error status (with the request sent), a 200 body that is not a search
 * result, or a connection that failed.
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
     * Reads [traceId] from `/api/v2/traces/<id>`, bounded by [window] as a search is. The ID goes
     * into the URL path, so one that is not 32 lowercase hex digits fails before any request.
     * Tempo's live store answers whatever it holds whatever the window, and the window only bounds
     * the blocks Tempo reads from storage, so a trace none of whose spans overlaps [window] is
     * [TraceLookup.OutsideWindow] even when Tempo returned it. A window that starts in the current
     * second or later is [TraceLookup.NotFound] without asking Tempo, as for [search].
     */
    override fun trace(
        traceId: String,
        window: TimeWindow,
    ): Result<TraceLookup> =
        when {
            !CANONICAL_ID.matches(traceId) ->
                Result.failure(IllegalArgumentException("'$traceId' is not a trace ID of 32 lowercase hex digits"))
            window.startsInOrAfterSecondOf(clock.instant()) -> Result.success(TraceLookup.NotFound)
            else ->
                attempt {
                    val path = "$TRACE_PATH/$traceId?${windowParams(window).joinParams()}"
                    log.debug { "Reading a trace from Tempo: $path" }
                    val response = get(path, Constants.Tracing.SEARCH_TIMEOUT)
                    val detail =
                        when (response.code) {
                            Constants.HttpStatus.NOT_FOUND -> null
                            else -> decode(response, path) { TempoTraceResponse.parse(it).toDetail() }
                        }
                    lookupOf(detail, window)
                }
        }

    /** What [detail], as Tempo returned it, means for a lookup bounded by [window]. */
    private fun lookupOf(
        detail: TraceDetail?,
        window: TimeWindow,
    ): TraceLookup =
        when {
            detail == null || detail.spans.isEmpty() -> TraceLookup.NotFound
            detail.spans.none { it.overlaps(window) } -> TraceLookup.OutsideWindow
            else -> TraceLookup.Found(detail)
        }

    /** Renders the query outside the failure handling, so a rendering error is not shown as a Tempo failure. */
    private fun ask(request: TraceSearchRequest): Result<TraceSearchResult> {
        val query =
            when (val criteria = request.criteria) {
                is TraceCriteria.Filter -> TraceQl.render(criteria, request.order)
                is TraceCriteria.Native -> criteria.query
            }
        log.debug { "Searching Tempo: $query" }
        return attempt {
            val params =
                listOf("q" to query) +
                    windowParams(request.window) +
                    listOf(
                        "limit" to request.limit.toString(),
                        "spss" to Constants.Tracing.SPANS_PER_SPANSET.toString(),
                    )
            decode(get("$SEARCH_PATH?${params.joinParams()}", request.timeout), query) { TempoSearchResponse.parse(it).toResult() }
        }
    }

    /**
     * Runs [call] as a result: a [BackendReadException] is the failure. An [InterruptedIOException]
     * other than a timeout is the user stopping the command: it is not a result, so it propagates
     * with the thread's interrupt flag set.
     */
    private fun <T> attempt(call: () -> T): Result<T> =
        try {
            Result.success(call())
        } catch (e: InterruptedIOException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: BackendReadException) {
            Result.failure(e)
        }

    /** GETs [pathAndQuery] from Tempo, waiting [timeout]; a timeout or a failed connection is a [BackendReadException]. */
    private fun get(
        pathAndQuery: String,
        timeout: Duration,
    ): ObservabilityResponse =
        try {
            http.get(Constants.K8s.TEMPO_PORT, pathAndQuery, timeout)
        } catch (e: SocketTimeoutException) {
            throw BackendReadException.TimedOut(BACKEND, Constants.Tracing.BACKEND_READ, e)
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            throw BackendReadException.Unreachable(BACKEND, Constants.Tracing.BACKEND_READ, e)
        }

    /**
     * A 200 [response] decoded by [parse]; an error status fails with the [request] sent (a search's
     * query or a trace lookup's path), and a 200 body [parse] refuses names Tempo and its first line.
     * A malformed body is a
     * `SerializationException`, a malformed number a `NumberFormatException` and a malformed ID an
     * `IllegalArgumentException` from the base64 decoder, all an [IllegalArgumentException].
     */
    private fun <T> decode(
        response: ObservabilityResponse,
        request: String,
        parse: (String) -> T,
    ): T {
        val firstLine =
            response.body
                .lineSequence()
                .first()
                .ifBlank { Constants.Tracing.EMPTY_BODY }
        if (response.code != Constants.HttpStatus.OK) throw failure(response.code, firstLine, request)
        return try {
            parse(response.body)
        } catch (e: IllegalArgumentException) {
            throw BackendReadException.BadResponse(BACKEND, Constants.Tracing.BACKEND_READ, Constants.HttpStatus.OK, firstLine, e)
        }
    }

    /** The failure for an error [status]: a gateway timeout is a timeout, any other names the [request]. */
    private fun failure(
        status: Int,
        firstLine: String,
        request: String,
    ): BackendReadException =
        when (status) {
            Constants.HttpStatus.GATEWAY_TIMEOUT -> BackendReadException.TimedOut(BACKEND, Constants.Tracing.BACKEND_READ)
            else -> BackendReadException.BackendError(BACKEND, Constants.Tracing.BACKEND_READ, status, firstLine, request)
        }

    /** [window] as Tempo's `start` and `end`, in whole seconds that cover it. */
    private fun windowParams(window: TimeWindow): List<Pair<String, String>> =
        listOf(
            "start" to secondsRoundedDown(window.start).toString(),
            "end" to secondsRoundedUp(window.end).toString(),
        )

    private fun List<Pair<String, String>>.joinParams(): String =
        joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, StandardCharsets.UTF_8)}" }

    /** Whether this span is in [window] for any part of its time, ends included. */
    private fun SpanRecord.overlaps(window: TimeWindow): Boolean = !start.isAfter(window.end) && !end.isBefore(window.start)

    /** [instant] in whole epoch seconds, rounded down. */
    private fun secondsRoundedDown(instant: Instant): Long = instant.epochSecond

    /** [instant] in whole epoch seconds, rounded up. */
    private fun secondsRoundedUp(instant: Instant): Long = if (instant.nano == 0) instant.epochSecond else instant.epochSecond + 1

    private companion object {
        const val BACKEND = "Tempo"
        const val SEARCH_PATH = "/api/search"
        const val TRACE_PATH = "/api/v2/traces"
        val CANONICAL_ID = Regex("[0-9a-f]{32}")
    }
}
