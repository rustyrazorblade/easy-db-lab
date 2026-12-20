package com.rustyrazorblade.easydblab.services.tracing

import com.rustyrazorblade.easydblab.common.TimeWindow

/**
 * A [SpanMetricsReader] that answers [services], [buckets], [aggregate] and [exemplars] with the results a test
 * sets, and records every read, so a command test checks what it asked for without a metrics backend.
 */
class FakeSpanMetricsReader(
    var services: Result<List<ServiceSpans>> = Result.success(emptyList()),
    var buckets: Result<List<SpanBuckets>> = Result.success(emptyList()),
    var aggregate: Result<List<AggregateGroup>> = Result.success(emptyList()),
    var exemplars: Result<Map<String, SpanExemplar>> = Result.success(emptyMap()),
) : SpanMetricsReader {
    /** Every aggregate read, oldest first. */
    val aggregateReads = mutableListOf<AggregateQuery>()

    /** Every exemplar read, oldest first: the keys of the groups it asked for, in the order given. */
    val exemplarReads = mutableListOf<List<String>>()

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

    override fun exemplars(
        query: AggregateQuery,
        groups: List<AggregateGroup>,
    ): Result<Map<String, SpanExemplar>> {
        exemplarReads += groups.map { it.key }
        return exemplars
    }
}
