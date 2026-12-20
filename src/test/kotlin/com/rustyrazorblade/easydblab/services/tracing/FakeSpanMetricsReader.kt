package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.common.TimeWindow

/**
 * A [SpanMetricsReader] that answers [services], [buckets] and [aggregate] with the results a test sets, and
 * records the service and bucket reads, so a command test checks what it asked for without a metrics backend.
 */
class FakeSpanMetricsReader(
    var services: Result<List<ServiceSpans>> = Result.success(emptyList()),
    var buckets: Result<List<SpanBuckets>> = Result.success(emptyList()),
    var aggregate: Result<List<AggregateGroup>> = Result.success(emptyList()),
) : SpanMetricsReader {
    /** Every aggregate read, oldest first. */
    val aggregateReads = mutableListOf<AggregateQuery>()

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

    override fun aggregate(query: AggregateQuery): Result<List<AggregateGroup>> {
        aggregateReads += query
        return aggregate
    }
}
