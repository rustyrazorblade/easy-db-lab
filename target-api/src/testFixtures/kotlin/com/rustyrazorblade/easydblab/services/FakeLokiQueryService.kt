package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow

/**
 * A [LokiQueryService] that returns [result] and records each call, for command tests. A fake
 * rather than a Mockito mock, because Mockito cannot stub a Kotlin `Result`.
 */
class FakeLokiQueryService(
    var result: Result<List<String>> = Result.success(emptyList()),
) : LokiQueryService {
    /** One recorded call to [query]. */
    data class Call(
        val logql: String,
        val window: TimeWindow,
        val limit: Int,
    )

    /** Every call, oldest first. */
    val calls = mutableListOf<Call>()

    override fun query(
        logql: String,
        window: TimeWindow,
        limit: Int,
    ): Result<List<String>> {
        calls += Call(logql, window, limit)
        return result
    }
}
