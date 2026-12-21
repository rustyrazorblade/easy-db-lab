package com.rustyrazorblade.easydblab.services.tracing.mimir

import com.rustyrazorblade.easydblab.ContainerObservabilityHttp
import com.rustyrazorblade.easydblab.ObservabilityBackends
import com.rustyrazorblade.easydblab.OtlpResource
import com.rustyrazorblade.easydblab.OtlpSpan
import com.rustyrazorblade.easydblab.OtlpSpans
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.mimir.MimirManifestBuilder
import com.rustyrazorblade.easydblab.configuration.otel.ClusterCollector
import com.rustyrazorblade.easydblab.configuration.otel.OtelManifestBuilder
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import com.rustyrazorblade.easydblab.services.DefaultMimirQueryService
import com.rustyrazorblade.easydblab.services.PromMatcher
import com.rustyrazorblade.easydblab.services.PromQl
import com.rustyrazorblade.easydblab.services.PromSelector
import com.rustyrazorblade.easydblab.services.tracing.AggregateGroup
import com.rustyrazorblade.easydblab.services.tracing.AggregateQuery
import com.rustyrazorblade.easydblab.services.tracing.SpanDuration
import com.rustyrazorblade.easydblab.services.tracing.SpanGrouping
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import java.math.BigDecimal
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToLong

/**
 * Runs the cluster's rendered collector configuration, unedited, in front of the pinned Mimir, and
 * reads `tracing aggregate`'s groups through the real [MimirSpanMetricsReader]. As in
 * [SpanMetricsServicesIntegrationTest], every case has its own service and no warm-up span is
 * pushed.
 *
 * 1. 90 spans of 5 ms, 8 of 500 ms and 2 of 12 s: the median lies in the (4, 6] ms bucket, the
 *    99th percentile and the max are above the top bucket, and the p50 and p95 that
 *    [com.rustyrazorblade.easydblab.services.tracing.SpanBuckets.quantile] reads equal Mimir's
 *    `histogram_quantile` over the same counts at the same time. The group counts all 100 spans,
 *    and its (4, 6] ms bucket holds the 90 fast ones.
 * 2. Spans from two hosts, grouped by host, give two groups in the pushed ratio.
 * 3. Two failed spans among five give the group an error count of 2.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpanMetricsAggregateIntegrationTest {
    private companion object {
        const val TENANT = "acme"
        const val CLUSTER = "aggregate-lab-0123"
        const val CONTROL_HOST = "control0"
        const val CALLS = "traces_spanmetrics_calls_total"
        const val BUCKET_METRIC = "traces_spanmetrics_duration_milliseconds_bucket"
        const val FAST_MS = 5L
        const val SLOW_MS = 500L
        const val SLOWEST_MS = 12_000L
        const val FAST_SPANS = 90
        const val SLOW_SPANS = 8
        const val SLOWEST_SPANS = 2
        const val MILLIS_PER_SECOND = 1000L
        val ARRIVAL: Duration = Duration.ofMinutes(2)
        val POLL: Duration = Duration.ofSeconds(2)
        val BEFORE_PUSH: Duration = Duration.ofMinutes(2)
        val PAST_SAMPLE: Duration = Duration.ofSeconds(1)
        val QUANTILE_TOLERANCE = within(1e-6)
        val COUNT_TOLERANCE = within(1e-9)
    }

    private val docker = DockerClientFactory.instance().client()
    private val bucket = "span-aggregate-${UUID.randomUUID().toString().take(8)}"
    private val volume = "span-aggregate-${UUID.randomUUID().toString().take(8)}"
    private val containers = mutableListOf<GenericContainer<*>>()
    private lateinit var mimir: GenericContainer<*>
    private lateinit var collector: GenericContainer<*>
    private lateinit var mimirQueries: DefaultMimirQueryService
    private lateinit var reader: MimirSpanMetricsReader

    @BeforeAll
    fun startBackends() {
        SharedLocalStack.createBucket(bucket)
        docker.createVolumeCmd().withName(volume).exec()
        val state = mock<ClusterStateManager>().also { whenever(it.load()).thenReturn(ClusterState(name = "aggregate-lab")) }
        val templates = TemplateService(state)
        mimir =
            ObservabilityBackends
                .startMimir(
                    ObservabilityBackends.mimirConfig(
                        MimirManifestBuilder(templates).buildConfigMap().data.getValue(MimirManifestBuilder.CONFIG_FILE),
                    ),
                    volume,
                    bucket,
                    Constants.Observability.METRICS_ROOT,
                ).also { containers.add(it) }
        val config = OtelManifestBuilder(templates).buildConfigMap(emptyList()).data.getValue("otel-collector-config.yaml")
        collector =
            ClusterCollector
                .container(config, CONTROL_HOST, CLUSTER, TENANT)
                .withExtraHost("mimir.default.svc.cluster.local", bridgeAddress(mimir))
                .also {
                    it.start()
                    containers.add(it)
                }
        mimirQueries = DefaultMimirQueryService(ContainerObservabilityHttp(TENANT) { port -> ObservabilityBackends.baseUrl(mimir, port) })
        reader = MimirSpanMetricsReader(mimirQueries)
    }

    @AfterAll
    fun stopBackends() {
        containers.forEach { it.stop() }
        runCatching { docker.removeVolumeCmd(volume).exec() }
    }

    @Test
    fun `percentiles read from the buckets equal Mimir's and the slow tail is above the top bucket`() {
        val service = "latency-svc"
        val pushed = Instant.now()
        push(
            OtlpResource(
                service,
                spans =
                    spans("latency-op", FAST_SPANS, FAST_MS) + spans("latency-op", SLOW_SPANS, SLOW_MS) +
                        spans("latency-op", SLOWEST_SPANS, SLOWEST_MS),
            ),
        )
        val arrived = awaitTotal(service, "latency-op", (FAST_SPANS + SLOW_SPANS + SLOWEST_SPANS).toDouble())
        val window = TimeWindow(pushed.minus(BEFORE_PUSH), arrived.plus(PAST_SAMPLE))

        val group = reader.aggregate(AggregateQuery(CLUSTER, service, window)).getOrThrow().single()

        assertThat(group.key).isEqualTo("latency-op")
        // Every pushed span is counted, and the 5 ms spans all land in the (4, 6] ms bucket.
        assertThat(group.buckets.count).isCloseTo((FAST_SPANS + SLOW_SPANS + SLOWEST_SPANS).toDouble(), COUNT_TOLERANCE)
        val cumulativeAt = group.buckets.buckets.associate { it.bound to it.cumulative }
        assertThat(cumulativeAt.getValue(4.0)).isCloseTo(0.0, COUNT_TOLERANCE)
        assertThat(cumulativeAt.getValue(6.0)).isCloseTo(FAST_SPANS.toDouble(), COUNT_TOLERANCE)
        val median = group.buckets.quantile(0.5)
        assertThat(median).isInstanceOf(SpanDuration.Within::class.java)
        assertThat((median as SpanDuration.Within).ms).isGreaterThan(4.0).isLessThanOrEqualTo(6.0)
        assertThat(group.buckets.quantile(0.99)).isInstanceOf(SpanDuration.AboveTop::class.java)
        assertThat(group.buckets.maxBucket).isInstanceOf(SpanDuration.AboveTop::class.java)
        listOf(0.5, 0.95).forEach { q ->
            val expected = mimirQuantile(q, service, window)
            assertThat((group.buckets.quantile(q) as SpanDuration.Within).ms).describedAs("p$q").isCloseTo(expected, QUANTILE_TOLERANCE)
        }
    }

    @Test
    fun `grouping by host gives one group per host in the pushed ratio`() {
        val service = "aggregate-hosts-svc"
        val pushed = Instant.now()
        push(
            OtlpResource(service, host = "app-a", spans = spans("hosts-op", 2, FAST_MS)),
            OtlpResource(service, host = "app-b", spans = spans("hosts-op", 5, FAST_MS)),
        )
        val arrived = awaitTotal(service, "hosts-op", 7.0)

        val groups =
            reader
                .aggregate(
                    AggregateQuery(CLUSTER, service, TimeWindow(pushed.minus(BEFORE_PUSH), arrived.plus(PAST_SAMPLE)), SpanGrouping.HOST),
                ).getOrThrow()

        assertThat(groups.map { it.key to it.buckets.count.roundToLong() }).containsExactly("app-a" to 2L, "app-b" to 5L)
        assertThat(groups.map(AggregateGroup::errorCount)).containsOnly(0.0)
    }

    @Test
    fun `a failed span is counted in the group's error count`() {
        val service = "aggregate-errors-svc"
        val pushed = Instant.now()
        push(OtlpResource(service, spans = spans("errors-op", 3, FAST_MS) + spans("errors-op", 2, FAST_MS, error = true)))
        val arrived = awaitTotal(service, "errors-op", 5.0)

        val group =
            reader
                .aggregate(AggregateQuery(CLUSTER, service, TimeWindow(pushed.minus(BEFORE_PUSH), arrived.plus(PAST_SAMPLE))))
                .getOrThrow()
                .single()

        assertThat(group.buckets.count).isCloseTo(5.0, COUNT_TOLERANCE)
        assertThat(group.errorCount).isCloseTo(2.0, COUNT_TOLERANCE)
    }

    /** Mimir's own `histogram_quantile` over the service's buckets at [window]'s end, the rule [SpanBuckets.quantile] copies. */
    private fun mimirQuantile(
        q: Double,
        service: String,
        window: TimeWindow,
    ): Double {
        val selector =
            PromSelector(
                BUCKET_METRIC,
                listOf(PromMatcher.eq("cluster", CLUSTER), PromMatcher.eq("source", ""), PromMatcher.eq("service_name", service)),
            )
        val length = Duration.between(window.start, window.end)
        val promql = "histogram_quantile($q, ${PromQl.sumBy(listOf("le"), PromQl.windowCount(selector, length))})"
        val result = mimirQueries.query(promql, at = window.end, timeout = Constants.Tracing.METRICS_TIMEOUT).getOrThrow()
        return checkNotNull(result.single().numericValue()) { "Mimir gave no value for $promql" }
    }

    /**
     * Polls Mimir until the latest values of every series of [service]'s [operation] sum to
     * [total], and returns the latest of their timestamps.
     */
    private fun awaitTotal(
        service: String,
        operation: String,
        total: Double,
    ): Instant =
        checkNotNull(
            pollUntilOrThrow(
                what = "series of $service/$operation summing to $total",
                timeout = ARRIVAL,
                interval = POLL,
                timeoutException = { message, cause ->
                    IllegalStateException("$message; collector export failures:\n${ClusterCollector.exportFailures(collector)}", cause)
                },
                done = { found: Instant? -> found != null },
                poll = {
                    val latest = samples(service, operation).mapNotNull { series -> series.maxByOrNull { it.first } }
                    latest.maxOfOrNull { it.first }?.takeIf { latest.sumOf { it.second } == total }
                },
            ),
        )

    /** The samples of the last 10 minutes of each series of [service]'s [operation], as (time, value), one list per series. */
    private fun samples(
        service: String,
        operation: String,
    ): List<List<Pair<Instant, Double>>> {
        val selector = """$CALLS{cluster="$CLUSTER", service_name="$service", span_name="$operation"}[10m]"""
        val url =
            "${ObservabilityBackends.baseUrl(mimir, Constants.K8s.MIMIR_HTTP_PORT)}/prometheus/api/v1/query?query=" +
                URLEncoder.encode(selector, Charsets.UTF_8)
        return ClusterCollector.results(ObservabilityBackends.get(url, TENANT).body()).map { result ->
            result.getValue("values").jsonArray.map { point ->
                val (time, value) = point.jsonArray.map { it.jsonPrimitive.content }
                Instant.ofEpochMilli(BigDecimal(time).multiply(BigDecimal(MILLIS_PER_SECOND)).toLong()) to value.toDouble()
            }
        }
    }

    private fun push(vararg resources: OtlpResource) =
        OtlpSpans
            .of(*resources.map { it.copy(attributes = it.attributes + ("cluster" to CLUSTER)) }.toTypedArray())
            .push(collector.getMappedPort(Constants.K8s.OTEL_HTTP_PORT), TENANT, collector.host)

    /** [count] spans named [name] of [durationMs], each in its own trace, that ended now. */
    private fun spans(
        name: String,
        count: Int,
        durationMs: Long,
        error: Boolean = false,
    ): List<OtlpSpan> =
        List(count) {
            OtlpSpan(
                traceId = hex(32),
                spanId = hex(16),
                name = name,
                startNanos = (System.currentTimeMillis() - durationMs) * OtlpSpan.NANOS_PER_MILLI,
                durationNanos = durationMs * OtlpSpan.NANOS_PER_MILLI,
                error = error,
            )
        }

    private fun hex(digits: Int): String =
        UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .repeat(2)
            .take(digits)

    /** [container]'s address on Docker's default bridge, which every container here shares. */
    private fun bridgeAddress(container: GenericContainer<*>): String {
        val networks =
            docker
                .inspectContainerCmd(container.containerId)
                .exec()
                .networkSettings.networks
        return checkNotNull(networks["bridge"]?.ipAddress) { "no address on the default bridge: $networks" }
    }
}
