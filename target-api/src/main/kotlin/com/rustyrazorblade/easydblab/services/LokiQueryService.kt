package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.LogQl

/**
 * Runs LogQL queries against the cluster's Loki, in the cluster's tenant, for the commands that
 * print logs (`logs query`, `spark logs`, the failed EMR step lookup). Build the query with [LogQl].
 */
interface LokiQueryService {
    /**
     * Runs [logql] over the last [since] (a duration such as `1h`, `30m`, `1d`) and returns up to
     * [limit] lines, newest first, formatted for display.
     */
    fun query(
        logql: String,
        since: String,
        limit: Int,
    ): Result<List<String>>
}
