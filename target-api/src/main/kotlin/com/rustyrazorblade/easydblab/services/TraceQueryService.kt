package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import java.time.Duration
import java.time.Instant

/**
 * Searches the cluster's trace store, in the cluster's tenant, for the `tracing` commands.
 *
 * The port names no backend and no query language: a request carries structured criteria (or the
 * user's raw query, passed through untouched), and the answer is a list of [TraceSummary]. The
 * adapter that speaks the backend's API and language lives beside the backend, so a target that
 * brings its own trace store implements this interface there.
 */
interface TraceQueryService {
    /**
     * Runs [request] and returns its traces, or the failure. A failure is a [TraceSearchException]
     * when the backend answered with an error or did not answer in time.
     */
    fun search(request: TraceSearchRequest): Result<TraceSearchResult>
}

/**
 * One trace search: what to match ([criteria]), over which [window], at most [limit] traces, which
 * traces to prefer when more than [limit] match ([order]), and how long to wait for the answer
 * ([timeout]; a caller that runs several searches under one deadline passes the time left).
 *
 * @throws IllegalArgumentException when [limit] or [timeout] is not positive.
 */
data class TraceSearchRequest(
    val criteria: TraceCriteria,
    val window: TimeWindow,
    val limit: Int,
    val order: TraceOrder,
    val timeout: Duration = Constants.Tracing.SEARCH_TIMEOUT,
) {
    init {
        require(limit > 0) { "A trace search limit must be positive: $limit" }
        require(timeout.isPositive) { "A trace search timeout must be positive: $timeout" }
    }
}

/** Which matching traces a search returns when more match than its limit. */
enum class TraceOrder {
    /** The newest matching traces in the window. */
    RECENT,

    /** Whichever matching traces the backend finds first; cheaper on a large window. */
    ANY,
}

/** What a trace search matches: structured options, or the user's own query. */
sealed interface TraceCriteria {
    /**
     * Traces of one [cluster] that hold a span of [service], narrowed by every other field that is
     * set. [minDuration] and [maxDuration] bound the whole trace's duration. [errorsOnly] keeps
     * traces with an error span anywhere, in any service. [attributes] are span or resource
     * attributes by key, compared as the adapter types the value (a number or `true`/`false` as
     * that type, anything else as a string). [host] is the `host.name` of the matching span.
     */
    data class Filter(
        val cluster: String,
        val service: String,
        val operation: String? = null,
        val minDuration: Duration? = null,
        val maxDuration: Duration? = null,
        val errorsOnly: Boolean = false,
        val attributes: Map<String, String> = emptyMap(),
        val host: String? = null,
    ) : TraceCriteria

    /**
     * The user's raw query, sent unchanged in the backend's own language. It is not scoped to the
     * cluster, and the order hint is not added to it: what the user typed is what runs.
     */
    data class Native(
        val query: String,
    ) : TraceCriteria
}

/**
 * One matching trace.
 *
 * @property traceId 32 lowercase hex digits.
 * @property start when the trace's first span started.
 * @property rootService the root span's service, or null when the root span has not arrived.
 * @property rootOperation the root span's operation, or null when the root span has not arrived.
 * @property duration the trace's duration, zero when the backend reports none (under 1 ms).
 * @property spanCount every span of the trace, or null when the backend did not count them.
 * @property errorSpanCount the error spans of the trace, or null when the backend did not count them.
 * @property hosts the distinct `host.name` values of the matched spans the backend returned, in order.
 * @property moreHosts true when the backend matched more spans than it returned, so [hosts] may be partial.
 */
data class TraceSummary(
    val traceId: String,
    val start: Instant,
    val rootService: String?,
    val rootOperation: String?,
    val duration: Duration,
    val spanCount: Int?,
    val errorSpanCount: Int?,
    val hosts: List<String>,
    val moreHosts: Boolean,
)

/**
 * The traces a search matched, in the backend's order, and how many bytes it read to find them
 * ([inspectedBytes], null when the backend does not say).
 */
data class TraceSearchResult(
    val traces: List<TraceSummary>,
    val inspectedBytes: Long?,
)

/**
 * Why a trace search failed at the backend. A command reports [TimedOut] with advice to narrow
 * the search, [BackendError] with the backend's own words and the query it was sent,
 * [BadResponse] with what came back, and [Unreachable] with the connection's failure. Each names
 * its backend, so the command's text does too.
 */
sealed class TraceSearchException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The name of the backend that failed, for the message the user reads. */
    abstract val backend: String

    /** [backend] answered [status] to [query], with [firstLine] the first line of its body. */
    class BackendError(
        override val backend: String,
        val status: Int,
        val firstLine: String,
        val query: String,
    ) : TraceSearchException("$backend search failed with status $status: $firstLine")

    /** [backend] answered [status] with a body that is not a search result; [firstLine] is its first line. */
    class BadResponse(
        override val backend: String,
        val status: Int,
        val firstLine: String,
        cause: Throwable,
    ) : TraceSearchException("$backend answered status $status with a body that is not a search result: $firstLine", cause)

    /** [backend] could not be reached, or the connection failed before it answered. */
    class Unreachable(
        override val backend: String,
        cause: Throwable,
    ) : TraceSearchException("Could not reach $backend: ${cause.message ?: cause::class.simpleName}", cause)

    /** [backend] did not finish the search in time, on its side or ours. */
    class TimedOut(
        override val backend: String,
        cause: Throwable? = null,
    ) : TraceSearchException("$backend search timed out", cause)
}
