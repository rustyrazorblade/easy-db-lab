package com.rustyrazorblade.easydblab.services

/**
 * A [TraceQueryService] that answers each request with [answer] (by default [result]) and records
 * each request, for command tests. A fake rather than a Mockito mock, because Mockito cannot stub
 * a Kotlin `Result`.
 */
class FakeTraceQueryService(
    var result: Result<TraceSearchResult> = Result.success(TraceSearchResult(emptyList(), inspectedBytes = null)),
) : TraceQueryService {
    /** Every request, oldest first. */
    val requests = mutableListOf<TraceSearchRequest>()

    /** The answer to a request; a test that answers by the request's bounds replaces it. */
    var answer: (TraceSearchRequest) -> Result<TraceSearchResult> = { result }

    override fun search(request: TraceSearchRequest): Result<TraceSearchResult> {
        requests += request
        return answer(request)
    }
}
