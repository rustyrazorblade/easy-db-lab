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
import com.rustyrazorblade.easydblab.services.tracing.BucketQuery
import com.rustyrazorblade.easydblab.services.tracing.OperationSpans
import com.rustyrazorblade.easydblab.services.tracing.ServiceSpans
import com.rustyrazorblade.easydblab.services.tracing.SpanGrouping
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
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
 * reads the span metrics it writes through the real [MimirSpanMetricsReader]. It proves the
 * counting rule of `PromQl.windowCount` against the connector's real series. Every count, of
 * `services` and of `buckets`, is read from the duration histogram's `+Inf` bucket, and each wait
 * reads that bucket's samples: the connector writes a new calls series with a 0 first sample, but a
 * new histogram series starts at its count (issue 1377).
 *
 * 1. One burst of spans counts exactly in a window that ends 1 s after the burst's first flush,
 *    when the calls counter still reads 0 (the "born in the window" arm).
 * 2. A series born in the window counts its first flush too, beside an older series of the same
 *    service that grows by a known count, and the service's sum is exact.
 * 3. A series that already had a sample before the window and grows inside it is listed (the
 *    `increase` arm, and the connector never expires a series).
 * 4. That series with no new span in the window is not listed (`> 0`).
 * 5. Spans of one service from two hosts count on two `host_name` series, in the pushed ratio.
 *
 * Every case has its own service, so one collector and one Mimir serve them all. No case pushes a
 * warm-up span: the first flush must carry the data. Cases 3 and 4 start their window 1 s after
 * their first sample's timestamp, so the minute before the window always holds a sample.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpanMetricsServicesIntegrationTest {
    private companion object {
        const val TENANT = "acme"
        const val CLUSTER = "spans-lab-0123"
        const val CONTROL_HOST = "control0"
        const val BUCKET_METRIC = "traces_spanmetrics_duration_milliseconds_bucket"
        val ARRIVAL: Duration = Duration.ofMinutes(2)
        val POLL: Duration = Duration.ofSeconds(2)
        val BEFORE_PUSH: Duration = Duration.ofMinutes(2)
        val PAST_FIRST_SAMPLE: Duration = Duration.ofSeconds(1)
        val SECOND_SPAN_AFTER: Duration = Duration.ofSeconds(60)

        /** Three 15 s flushes: a second span the series has not counted by then, it never will. */
        val REBORN_WAIT: Duration = Duration.ofSeconds(60)
        const val MILLIS_PER_SECOND = 1000L
    }

    private val docker = DockerClientFactory.instance().client()
    private val bucket = "span-metrics-${UUID.randomUUID().toString().take(8)}"
    private val volume = "span-metrics-${UUID.randomUUID().toString().take(8)}"
    private val containers = mutableListOf<GenericContainer<*>>()
    private lateinit var mimir: GenericContainer<*>
    private lateinit var collector: GenericContainer<*>
    private lateinit var reader: MimirSpanMetricsReader

    @BeforeAll
    fun startBackends() {
        SharedLocalStack.createBucket(bucket)
        docker.createVolumeCmd().withName(volume).exec()
        val state = mock<ClusterStateManager>().also { whenever(it.load()).thenReturn(ClusterState(name = "spans-lab")) }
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
        reader =
            MimirSpanMetricsReader(
                DefaultMimirQueryService(ContainerObservabilityHttp(TENANT) { port -> ObservabilityBackends.baseUrl(mimir, port) }),
            )
    }

    @AfterAll
    fun stopBackends() {
        containers.forEach { it.stop() }
        runCatching { docker.removeVolumeCmd(volume).exec() }
    }

    @Test
    fun `one burst of spans in one flush gives the service, its operation and the exact count`() {
        val service = "burst-svc"
        val pushed = Instant.now()

        push(OtlpResource(service, spans = spans("burst-op", 7)))
        val firstSample = awaitSample(service, "burst-op") { it == 7.0 }

        val burstWindow = TimeWindow(pushed.minus(BEFORE_PUSH), firstSample.at.plusSeconds(1))
        val services = reader.services(CLUSTER, burstWindow).getOrThrow()

        assertThat(services.filter { it.service == service })
            .containsExactly(ServiceSpans(service, 7, listOf(OperationSpans("burst-op", 7))))
        assertThat(spanCounts(BucketQuery(CLUSTER, service, burstWindow))).containsExactly(null to 7L)
    }

    @Test
    fun `a series born in the window counts its first flush, beside an old series that grows`() {
        val service = "growth-svc"
        push(OtlpResource(service, spans = spans("old-op", 2)))
        val start = awaitSample(service, "old-op") { it == 2.0 }.at.plus(PAST_FIRST_SAMPLE)

        push(OtlpResource(service, spans = spans("new-op", 3)))
        awaitSample(service, "new-op") { it == 3.0 }
        push(OtlpResource(service, spans = spans("new-op", 4) + spans("old-op", 1)))
        val grown = maxOf(awaitSample(service, "new-op") { it == 7.0 }.at, awaitSample(service, "old-op") { it == 3.0 }.at)
        val end = maxOf(grown.plus(PAST_FIRST_SAMPLE), start.plus(Constants.Tracing.MIN_METRICS_WINDOW))
        awaitSample(service, "old-op", at = end) { true }

        val services = reader.services(CLUSTER, TimeWindow(start, end)).getOrThrow()

        assertThat(services.filter { it.service == service })
            .containsExactly(ServiceSpans(service, 8, listOf(OperationSpans("new-op", 7), OperationSpans("old-op", 1))))
        assertThat(spanCounts(BucketQuery(CLUSTER, service, TimeWindow(start, end), by = SpanGrouping.OPERATION)))
            .containsExactly("new-op" to 7L, "old-op" to 1L)
    }

    /**
     * The second span is pushed 60 s after the first, at least two flushes past the 20 s expiry of
     * this case's control: with an expiry the histogram series is reborn with the value 1, and
     * `increase` over 1, 1 reads 0. So the wait after the second push takes the sample of value 2
     * or, when none has come [REBORN_WAIT] after the push, the last sample since the push, and the
     * control fails at the assertion, not in a wait. The window ends at the later of that sample's timestamp + 1 s and a minute after
     * its start (panel finding T25); only a window that ends past that sample waits for Mimir to
     * hold a sample at its end.
     */
    @Test
    fun `a series that grows inside the window after a sample before it is listed`() {
        val service = "steady-svc"
        val pushed = Instant.now()
        push(OtlpResource(service, spans = spans("steady-op", 1)))
        val start = awaitSample(service, "steady-op") { it == 1.0 }.at.plus(PAST_FIRST_SAMPLE)

        Thread.sleep(Duration.between(Instant.now(), pushed.plus(SECOND_SPAN_AFTER)).toMillis().coerceAtLeast(0))
        val secondPushed = Instant.now()
        push(OtlpResource(service, spans = spans("steady-op", 1)))
        val second =
            awaitFirst("the sample of steady-svc/steady-op that counts the second span") {
                val sincePush = samples(service, "steady-op").flatten().filter { !it.at.isBefore(secondPushed) }.sortedBy { it.at }
                sincePush.firstOrNull { it.value == 2.0 }
                    ?: sincePush.lastOrNull()?.takeIf { !Instant.now().isBefore(secondPushed.plus(REBORN_WAIT)) }
            }.at
        val end = maxOf(second.plus(PAST_FIRST_SAMPLE), start.plus(Constants.Tracing.MIN_METRICS_WINDOW))
        if (end.isAfter(second.plus(PAST_FIRST_SAMPLE))) awaitSample(service, "steady-op", at = end) { true }

        val services = reader.services(CLUSTER, TimeWindow(start, end)).getOrThrow()

        assertThat(services.filter { it.service == service })
            .containsExactly(ServiceSpans(service, 1, listOf(OperationSpans("steady-op", 1))))
        assertThat(spanCounts(BucketQuery(CLUSTER, service, TimeWindow(start, end)))).containsExactly(null to 1L)
    }

    @Test
    fun `a series with a sample before the window and no new span in it is not listed`() {
        val service = "flat-svc"
        push(OtlpResource(service, spans = spans("flat-op", 1)))
        val start = awaitSample(service, "flat-op") { it == 1.0 }.at.plus(PAST_FIRST_SAMPLE)
        val end = start.plus(Constants.Tracing.MIN_METRICS_WINDOW)
        awaitSample(service, "flat-op", at = end) { true }

        val services = reader.services(CLUSTER, TimeWindow(start, end)).getOrThrow()

        assertThat(services.map { it.service }).doesNotContain(service)
    }

    @Test
    fun `spans of one service from two hosts count on two host series in the pushed ratio`() {
        val service = "hosts-svc"
        val pushed = Instant.now()

        push(
            OtlpResource(service, host = "app-a", spans = spans("hosts-op", 2)),
            OtlpResource(service, host = "app-b", spans = spans("hosts-op", 5)),
        )
        val total = awaitTotal(service, "hosts-op", 7.0)

        val byHost =
            reader
                .buckets(BucketQuery(CLUSTER, service, TimeWindow(pushed.minus(BEFORE_PUSH), total.at), by = SpanGrouping.HOST))
                .getOrThrow()

        assertThat(byHost.map { it.group to it.count }).containsExactly("app-a" to 2.0, "app-b" to 5.0)
    }

    /**
     * Each group's span count from the duration histogram's `+Inf` bucket, rounded as
     * [MimirSpanMetricsReader.services] rounds it: `increase` extrapolates to the window's
     * ends, so a grown series reads a little above its whole count.
     */
    private fun spanCounts(query: BucketQuery): List<Pair<String?, Long>> =
        reader.buckets(query).getOrThrow().map { it.group to it.count.roundToLong() }

    /** One sample of the duration histogram's `+Inf` bucket: its timestamp and value. */
    private data class Sample(
        val at: Instant,
        val value: Double,
    )

    /**
     * Polls Mimir until [service]'s [operation] has a sample whose value [matches], at or after
     * [at] when given, and returns the first such sample. On a timeout the failure names the
     * collector's export failures.
     */
    private fun awaitSample(
        service: String,
        operation: String,
        at: Instant? = null,
        matches: (Double) -> Boolean,
    ): Sample =
        awaitFirst("a sample of $service/$operation${at?.let { " at or after $it" }.orEmpty()}") {
            samples(service, operation).flatten().sortedBy { it.at }.firstOrNull { sample ->
                matches(sample.value) && (at == null || !sample.at.isBefore(at))
            }
        }

    /**
     * Polls Mimir until the latest values of every series of [service]'s [operation] sum to
     * [total], and returns that sum at the latest of their timestamps. The host case writes one
     * series per host, flushed together but not always stamped with the same millisecond.
     */
    private fun awaitTotal(
        service: String,
        operation: String,
        total: Double,
    ): Sample =
        awaitFirst("series of $service/$operation summing to $total") {
            val latest = samples(service, operation).mapNotNull { series -> series.maxByOrNull { it.at } }
            Sample(latest.maxOfOrNull { it.at } ?: Instant.EPOCH, latest.sumOf { it.value }).takeIf { it.value == total }
        }

    private fun awaitFirst(
        what: String,
        look: () -> Sample?,
    ): Sample =
        checkNotNull(
            pollUntilOrThrow(
                what = what,
                timeout = ARRIVAL,
                interval = POLL,
                timeoutException = { message, cause ->
                    IllegalStateException("$message; collector export failures:\n${ClusterCollector.exportFailures(collector)}", cause)
                },
                done = { found: Sample? -> found != null },
                poll = look,
            ),
        )

    /** The `+Inf` bucket samples of the last 10 minutes of each series of [service]'s [operation], one list per series. */
    private fun samples(
        service: String,
        operation: String,
    ): List<List<Sample>> {
        val selector = """$BUCKET_METRIC{cluster="$CLUSTER", service_name="$service", span_name="$operation", le="+Inf"}[10m]"""
        val url =
            "${ObservabilityBackends.baseUrl(mimir, Constants.K8s.MIMIR_HTTP_PORT)}/prometheus/api/v1/query?query=" +
                URLEncoder.encode(selector, Charsets.UTF_8)
        return ClusterCollector.results(ObservabilityBackends.get(url, TENANT).body()).map { result ->
            result.getValue("values").jsonArray.map { point ->
                val (time, value) = point.jsonArray.map { it.jsonPrimitive.content }
                Sample(Instant.ofEpochMilli(BigDecimal(time).multiply(BigDecimal(MILLIS_PER_SECOND)).toLong()), value.toDouble())
            }
        }
    }

    private fun push(vararg resources: OtlpResource) =
        OtlpSpans
            .of(*resources.map { it.copy(attributes = it.attributes + ("cluster" to CLUSTER)) }.toTypedArray())
            .push(collector.getMappedPort(Constants.K8s.OTEL_HTTP_PORT), TENANT, collector.host)

    /** [count] spans named [name], each in its own trace. */
    private fun spans(
        name: String,
        count: Int,
    ): List<OtlpSpan> = List(count) { OtlpSpan(traceId = hex(32), spanId = hex(16), name = name) }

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
