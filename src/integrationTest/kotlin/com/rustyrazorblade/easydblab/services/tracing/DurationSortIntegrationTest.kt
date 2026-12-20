package com.rustyrazorblade.easydblab.services.tracing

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
import com.rustyrazorblade.easydblab.configuration.tempo.TempoManifestBuilder
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import com.rustyrazorblade.easydblab.services.DefaultMimirQueryService
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.tracing.mimir.MimirSpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.tempo.TempoTraceQueryService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs [DurationSortSearch] against the cluster's rendered collector, Tempo and Mimir, unedited,
 * on 1,000 fast traces (1ms) and 5 slow ones (1500ms) of one service. The span-duration buckets
 * the collector writes to Mimir put the first floor at 1400ms, so the slowest 5 come back from one
 * search over 1,005 traces, and that search finds exactly those 5; with no floor, a search of 500
 * sees only part of them, and finds 500. With the fast
 * operation, no bucket holds 5 spans above any bound, so the search runs with no floor and still
 * returns 5 traces within the 3 searches it may make.
 *
 * Every span starts at push time, because Tempo never indexes a span that started more than 2
 * minutes before it arrives, and the test waits until both backends hold every span before it
 * searches.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DurationSortIntegrationTest {
    private companion object {
        const val TENANT = "acme"
        const val CLUSTER = "duration-lab-0123"
        const val CONTROL_HOST = "control0"
        const val SERVICE = "dur-svc"
        const val FAST_OP = "fast-op"
        const val SLOW_OP = "slow-op"
        const val FAST = 1000
        const val SLOW = 5
        const val MOST_SEARCHES = 3
        val SLOW_DURATION: Duration = Duration.ofMillis(1500)
        val FAST_DURATION: Duration = Duration.ofMillis(1)

        /** The lower bound of the collector's bucket that holds the slow spans. */
        val FIRST_FLOOR: Duration = Duration.ofMillis(1400)
        val ARRIVAL: Duration = Duration.ofMinutes(2)
        val POLL: Duration = Duration.ofSeconds(2)
        val BEFORE_PUSH: Duration = Duration.ofMinutes(1)
        val MIMIR_HOST = "${Constants.K8s.MIMIR_APP_LABEL}.default.svc.cluster.local"
        val TEMPO_HOST = "${Constants.K8s.TEMPO_APP_LABEL}.default.svc.cluster.local"
    }

    /** Counts the searches [DurationSortSearch] sends to the real Tempo service. */
    private class CountingTraces(
        private val delegate: TraceQueryService,
    ) : TraceQueryService by delegate {
        val searches = AtomicInteger()

        override fun search(request: TraceSearchRequest): Result<TraceSearchResult> {
            searches.incrementAndGet()
            return delegate.search(request)
        }
    }

    private val docker = DockerClientFactory.instance().client()
    private val bucket = "duration-sort-${UUID.randomUUID().toString().take(8)}"
    private val mimirVolume = "duration-mimir-${UUID.randomUUID().toString().take(8)}"
    private val tempoVolume = "duration-tempo-${UUID.randomUUID().toString().take(8)}"
    private val network: Network = Network.newNetwork()
    private val containers = mutableListOf<GenericContainer<*>>()
    private lateinit var tempo: TempoTraceQueryService
    private lateinit var spanMetrics: MimirSpanMetricsReader
    private lateinit var collector: GenericContainer<*>
    private lateinit var pushed: Instant

    private val slowIds = List(SLOW) { String.format(Locale.ROOT, "5%031x", it + 1) }

    @BeforeAll
    fun startBackendsAndPush() {
        SharedLocalStack.createBucket(bucket)
        docker.createVolumeCmd().withName(mimirVolume).exec()
        docker.createVolumeCmd().withName(tempoVolume).exec()
        val state = mock<ClusterStateManager>().also { whenever(it.load()).thenReturn(ClusterState(name = "duration-lab")) }
        val templates = TemplateService(state)
        val mimir =
            ObservabilityBackends
                .startMimir(
                    ObservabilityBackends.mimirConfig(
                        MimirManifestBuilder(templates).buildConfigMap().data.getValue(MimirManifestBuilder.CONFIG_FILE),
                    ),
                    mimirVolume,
                    bucket,
                    Constants.Observability.METRICS_ROOT,
                ).also { serve(it, MIMIR_HOST) }
        val tempoContainer =
            ObservabilityBackends
                .startTempo(
                    ObservabilityBackends.tempoConfig(
                        TempoManifestBuilder(templates).buildConfigMap().data.getValue(TempoManifestBuilder.CONFIG_FILE),
                    ),
                    tempoVolume,
                    bucket,
                    Constants.Observability.TRACES_ROOT,
                    CLUSTER,
                ).also { serve(it, TEMPO_HOST) }
        val config = OtelManifestBuilder(templates).buildConfigMap(emptyList()).data.getValue("otel-collector-config.yaml")
        collector =
            ClusterCollector
                .container(config, CONTROL_HOST, CLUSTER, TENANT)
                .withNetwork(network)
                .also {
                    it.start()
                    containers.add(it)
                }
        tempo =
            TempoTraceQueryService(
                ContainerObservabilityHttp(TENANT) { port -> ObservabilityBackends.baseUrl(tempoContainer, port) },
                Clock.systemUTC(),
            )
        spanMetrics =
            MimirSpanMetricsReader(
                DefaultMimirQueryService(ContainerObservabilityHttp(TENANT) { port -> ObservabilityBackends.baseUrl(mimir, port) }),
            )
        pushed = Instant.now()
        push()
        awaitBuckets()
        awaitSearchable()
    }

    @AfterAll
    fun stopBackends() {
        containers.forEach { it.stop() }
        runCatching { docker.removeVolumeCmd(mimirVolume).exec() }
        runCatching { docker.removeVolumeCmd(tempoVolume).exec() }
        network.close()
    }

    @Test
    fun `the slowest 5 of 1,005 traces are the 5 slow ones`() {
        val traces = CountingTraces(tempo)

        val slowest = DurationSortSearch(traces, spanMetrics, Clock.systemUTC()).search(filter(), window(), SLOW).getOrThrow()

        assertThat(slowest.result.traces.map { it.traceId }).containsExactlyInAnyOrderElementsOf(slowIds)
        assertThat(slowest.outcome).isEqualTo(SlowestOutcome.Searched(FloorStep.Above(FIRST_FLOOR), SLOW))
        assertThat(traces.searches.get()).isLessThanOrEqualTo(MOST_SEARCHES)
    }

    @Test
    fun `the fast operation returns 5 fast traces in at most 3 searches`() {
        val traces = CountingTraces(tempo)

        val slowest =
            DurationSortSearch(traces, spanMetrics, Clock.systemUTC())
                .search(filter(operation = FAST_OP), window(), SLOW)
                .getOrThrow()

        assertThat(slowest.result.traces).hasSize(SLOW)
        assertThat(slowest.result.traces.map { it.rootOperation }).containsOnly(FAST_OP)
        assertThat(slowest.outcome).isEqualTo(SlowestOutcome.Searched(FloorStep.NoFloor(null), Constants.Tracing.DURATION_SORT_SAMPLE))
        assertThat(traces.searches.get()).isEqualTo(1)
    }

    private fun filter(operation: String? = null): TraceCriteria.Filter = TraceCriteria.Filter(CLUSTER, SERVICE, operation = operation)

    private fun window(): TimeWindow = TimeWindow(pushed.minus(BEFORE_PUSH), Instant.now())

    private fun serve(
        backend: GenericContainer<*>,
        serviceName: String,
    ) {
        containers.add(backend)
        ObservabilityBackends.attachAsService(backend, network.id, serviceName)
    }

    /** Pushes the fast and the slow spans, each the root of its own trace, through the collector. */
    private fun push() {
        val now = Instant.now()
        val startNanos = now.toEpochMilli() * OtlpSpan.NANOS_PER_MILLI
        val fast =
            List(FAST) {
                OtlpSpan(
                    traceId = String.format(Locale.ROOT, "%032x", it + 1),
                    spanId = String.format(Locale.ROOT, "%016x", it + 1),
                    name = FAST_OP,
                    startNanos = startNanos,
                    durationNanos = FAST_DURATION.toNanos(),
                )
            }
        val slow =
            slowIds.mapIndexed { index, traceId ->
                OtlpSpan(
                    traceId = traceId,
                    spanId = String.format(Locale.ROOT, "5%015x", index + 1),
                    name = SLOW_OP,
                    startNanos = startNanos - SLOW_DURATION.toNanos(),
                    durationNanos = SLOW_DURATION.toNanos(),
                )
            }
        OtlpSpans
            .of(OtlpResource(SERVICE, attributes = mapOf("cluster" to CLUSTER), spans = fast + slow))
            .push(collector.getMappedPort(Constants.K8s.OTEL_HTTP_PORT), TENANT, collector.host)
    }

    /** Waits until the span-duration buckets in Mimir count every pushed span. */
    private fun awaitBuckets() {
        val total = (FAST + SLOW).toDouble()
        pollUntilOrThrow(
            what = "span-duration buckets counting $total spans",
            timeout = ARRIVAL,
            interval = POLL,
            timeoutException = { message, cause ->
                IllegalStateException("$message; collector export failures:\n${ClusterCollector.exportFailures(collector)}", cause)
            },
            done = { count: Double -> count == total },
            poll = {
                spanMetrics
                    .buckets(BucketQuery(CLUSTER, SERVICE, window()))
                    .getOrThrow()
                    .sumOf { it.count }
            },
        )
    }

    /** Waits until Tempo finds the slow traces and a full sample of the fast ones. */
    private fun awaitSearchable() {
        pollUntilOrThrow(
            what = "Tempo finding $SLOW slow and ${Constants.Tracing.DURATION_SORT_SAMPLE} fast traces",
            timeout = ARRIVAL,
            interval = POLL,
            timeoutException = { message, cause ->
                IllegalStateException("$message; collector export failures:\n${ClusterCollector.exportFailures(collector)}", cause)
            },
            done = { found: Pair<Int, Int> -> found == SLOW to Constants.Tracing.DURATION_SORT_SAMPLE },
            poll = { found(filter(operation = SLOW_OP)) to found(filter(operation = FAST_OP)) },
        )
    }

    private fun found(criteria: TraceCriteria): Int =
        tempo
            .search(TraceSearchRequest(criteria, window(), Constants.Tracing.DURATION_SORT_SAMPLE, TraceOrder.ANY))
            .getOrThrow()
            .traces.size
}
