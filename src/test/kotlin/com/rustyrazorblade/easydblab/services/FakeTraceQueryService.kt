package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow

/**
 * A [TraceQueryService] that answers each search with [answer] (by default [result]) and each trace
 * lookup with [traceResult], and records both, for command tests. A fake rather than a Mockito
 * mock, because Mockito cannot stub a Kotlin `Result`.
 */
class FakeTraceQueryService(
    var result: Result<TraceSearchResult> = Result.success(TraceSearchResult(emptyList(), inspectedBytes = null)),
    var traceResult: Result<TraceLookup> = Result.success(TraceLookup.NotFound),
) : TraceQueryService {
    /** Every request, oldest first. */
    val requests = mutableListOf<TraceSearchRequest>()

    /** The answer to a request; a test that answers by the request's bounds replaces it. */
    var answer: (TraceSearchRequest) -> Result<TraceSearchResult> = { result }

    /** Every trace lookup as (trace ID, window), oldest first. */
    val lookups = mutableListOf<Pair<String, TimeWindow>>()

    override fun trace(
        traceId: String,
        window: TimeWindow,
    ): Result<TraceLookup> {
        lookups += traceId to window
        return traceResult
    }

    override fun search(request: TraceSearchRequest): Result<TraceSearchResult> {
        requests += request
        return answer(request)
    }
}
