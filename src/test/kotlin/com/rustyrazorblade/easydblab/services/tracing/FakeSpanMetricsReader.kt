package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.common.TimeWindow

/**
 * A [SpanMetricsReader] that answers [services] and [buckets] with the results a test sets, and
 * records the service and bucket reads, so a command test checks what it asked for without a metrics backend.
 */
class FakeSpanMetricsReader(
    var services: Result<List<ServiceSpans>> = Result.success(emptyList()),
    var buckets: Result<List<SpanBuckets>> = Result.success(emptyList()),
) : SpanMetricsReader {
    /** Every service read, oldest first: the cluster and the window. */
    val serviceReads = mutableListOf<Pair<String, TimeWindow>>()

    /** Every bucket read, oldest first. */
    val bucketReads = mutableListOf<BucketQuery>()

    override fun services(
        cluster: String,
        window: TimeWindow,
    ): Result<List<ServiceSpans>> {
        serviceReads += cluster to window
        return services
    }

    override fun buckets(query: BucketQuery): Result<List<SpanBuckets>> {
        bucketReads += query
        return buckets
    }
}
