package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.LogQl

/**
 * Runs LogQL queries against the cluster's Loki, in the cluster's tenant, for the commands that
 * print logs (`logs query`, `spark logs`, the failed EMR step lookup). Build the query with [LogQl].
 */
interface LokiQueryService {
    /**
     * Runs [logql] over [window] and returns up to [limit] lines, newest first, formatted for
     * display.
     */
    fun query(
        logql: String,
        window: TimeWindow,
        limit: Int,
    ): Result<List<String>>
}
