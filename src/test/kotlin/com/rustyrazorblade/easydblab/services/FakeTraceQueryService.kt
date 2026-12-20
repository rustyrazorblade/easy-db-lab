package com.rustyrazorblade.easydblab.services

/**
 * A [TraceQueryService] that returns [result] and records each request, for command tests. A fake
 * rather than a Mockito mock, because Mockito cannot stub a Kotlin `Result`.
 */
class FakeTraceQueryService(
    var result: Result<TraceSearchResult> = Result.success(TraceSearchResult(emptyList(), inspectedBytes = null)),
) : TraceQueryService {
    /** Every request, oldest first. */
    val requests = mutableListOf<TraceSearchRequest>()

    override fun search(request: TraceSearchRequest): Result<TraceSearchResult> {
        requests += request
        return result
    }
}
