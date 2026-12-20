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
import com.rustyrazorblade.easydblab.services.ExemplarSeries
import com.rustyrazorblade.easydblab.services.PromMatcher
import com.rustyrazorblade.easydblab.services.PromQl
import com.rustyrazorblade.easydblab.services.PromSelector
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import java.io.File
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Proves that the span-metrics exemplars reach Mimir end to end (design A6 of tracing-aggregate):
 * the cluster's rendered collector configuration, unedited, in front of the pinned Mimir, as in
 * [SpanMetricsServicesIntegrationTest]. Spans of one service with known trace IDs are pushed, one
 * of them 12 s long, and Mimir is read through the production [DefaultMimirQueryService.exemplars].
 *
 * 1. Every trace ID Mimir returns is one of the pushed spans' IDs.
 * 2. A call whose selector adds `le=~"\+Inf|10000"` (the top buckets, escaped by
 *    [PromQl.regexAlternation]) returns the 12 s span's trace ID and none of the fast spans': an
 *    exemplar sits on the bucket series that holds its value.
 *
 * The raw `query_exemplars` body is written to `build/test-results/exemplar-fixture/` once, so it
 * can be copied into the unit fixture `services/mimir/exemplars-response.json`. No warm-up span is
 * pushed: the first flush must carry the exemplars.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ExemplarsReachMimirIntegrationTest {
    private companion object {
        const val TENANT = "acme"
        const val CLUSTER = "exemplar-lab-0123"
        const val CONTROL_HOST = "control0"
        const val SERVICE = "exemplar-svc"
        const val BUCKET_METRIC = "traces_spanmetrics_duration_milliseconds_bucket"
        const val FAST_SPANS = 5
        val ARRIVAL: Duration = Duration.ofMinutes(2)
        val POLL: Duration = Duration.ofSeconds(2)
        val SLOW: Duration = Duration.ofSeconds(12)
        val BEFORE_PUSH: Duration = Duration.ofMinutes(2)
        val AFTER_ARRIVAL: Duration = Duration.ofMinutes(1)

        /** The connector's two top bucket bounds for a span over 10 s, as Mimir's `le` strings. */
        val TOP_BUCKETS = listOf("+Inf", "10000")
        val FIXTURE = File("build/test-results/exemplar-fixture/exemplars-response.json")
    }

    private val docker = DockerClientFactory.instance().client()
    private val bucket = "exemplars-${UUID.randomUUID().toString().take(8)}"
    private val volume = "exemplars-${UUID.randomUUID().toString().take(8)}"
    private val containers = mutableListOf<GenericContainer<*>>()
    private lateinit var mimir: GenericContainer<*>
    private lateinit var collector: GenericContainer<*>
    private lateinit var mimirQueries: DefaultMimirQueryService

    @BeforeAll
    fun startBackends() {
        SharedLocalStack.createBucket(bucket)
        docker.createVolumeCmd().withName(volume).exec()
        val state = mock<ClusterStateManager>().also { whenever(it.load()).thenReturn(ClusterState(name = "exemplar-lab")) }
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
        mimirQueries =
            DefaultMimirQueryService(ContainerObservabilityHttp(TENANT) { port -> ObservabilityBackends.baseUrl(mimir, port) })
    }

    @AfterAll
    fun stopBackends() {
        containers.forEach { it.stop() }
        runCatching { docker.removeVolumeCmd(volume).exec() }
    }

    @Test
    fun `the pushed spans' exemplars reach Mimir and the slow span's sits on the top bucket series`() {
        val pushedAt = Instant.now()
        val slow = span("slow-op", SLOW, startedAgo = SLOW)
        val fast = List(FAST_SPANS) { span("fast-op", Duration.ofMillis(1), startedAgo = Duration.ZERO) }
        OtlpSpans
            .of(OtlpResource(SERVICE, attributes = mapOf("cluster" to CLUSTER), spans = fast + slow))
            .push(collector.getMappedPort(Constants.K8s.OTEL_HTTP_PORT), TENANT, collector.host)
        val pushedIds = (fast + slow).map { it.traceId }.toSet()
        val window = TimeWindow(pushedAt.minus(BEFORE_PUSH), pushedAt.plus(ARRIVAL).plus(AFTER_ARRIVAL))
        val service = PromSelector(BUCKET_METRIC, listOf(PromMatcher.eq("cluster", CLUSTER), PromMatcher.eq("service_name", SERVICE)))

        val all = awaitExemplars("the slow span's exemplar of $SERVICE", service, window) { slow.traceId in it.traceIds() }
        saveFixture(service, window)
        val top = mimirQueries.exemplars(service.with(PromMatcher.re("le", PromQl.regexAlternation(TOP_BUCKETS))), window).getOrThrow()

        assertThat(all.traceIds()).isNotEmpty.isSubsetOf(pushedIds)
        assertThat(top.map { it.labels["le"] }).isNotEmpty.allMatch { it in TOP_BUCKETS }
        assertThat(top.traceIds()).contains(slow.traceId).doesNotContainAnyElementsOf(fast.map { it.traceId })
    }

    private fun List<ExemplarSeries>.traceIds(): Set<String> = flatMap { series -> series.exemplars.map { it.traceId } }.toSet()

    /** Polls Mimir's exemplars for [selector] until they satisfy [done]; a timeout names the collector's export failures. */
    private fun awaitExemplars(
        what: String,
        selector: PromSelector,
        window: TimeWindow,
        done: (List<ExemplarSeries>) -> Boolean,
    ): List<ExemplarSeries> =
        pollUntilOrThrow(
            what = what,
            timeout = ARRIVAL,
            interval = POLL,
            timeoutException = { message, cause ->
                IllegalStateException("$message; collector export failures:\n${ClusterCollector.exportFailures(collector)}", cause)
            },
            done = done,
            poll = { mimirQueries.exemplars(selector, window).getOrThrow() },
        )

    /** Writes Mimir's raw `query_exemplars` body for [selector] under `build/`, for the unit fixture. */
    private fun saveFixture(
        selector: PromSelector,
        window: TimeWindow,
    ) {
        val url =
            "${ObservabilityBackends.baseUrl(mimir, Constants.K8s.MIMIR_HTTP_PORT)}/prometheus/api/v1/query_exemplars" +
                "?query=${URLEncoder.encode(selector.render(), Charsets.UTF_8)}" +
                "&start=${window.start.epochSecond}&end=${window.end.epochSecond}"
        FIXTURE.parentFile.mkdirs()
        FIXTURE.writeText(ObservabilityBackends.get(url, TENANT).body())
    }

    /** A span named [name] of [duration], in its own trace, that started [startedAgo] before now. */
    private fun span(
        name: String,
        duration: Duration,
        startedAgo: Duration,
    ): OtlpSpan =
        OtlpSpan(
            traceId = hex(32),
            spanId = hex(16),
            name = name,
            startNanos = (System.currentTimeMillis() - startedAgo.toMillis()) * OtlpSpan.NANOS_PER_MILLI,
            durationNanos = duration.toNanos(),
        )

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
