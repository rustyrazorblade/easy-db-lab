package com.rustyrazorblade.easydblab.configuration.loki

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.ContainerObservabilityHttp
import com.rustyrazorblade.easydblab.LokiIngester
import com.rustyrazorblade.easydblab.ObservabilityBackends
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import com.rustyrazorblade.easydblab.services.DefaultLokiQueryService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import java.net.URI
import java.net.http.HttpRequest
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Runs `DefaultLokiQueryService` against the pinned Loki, with the configuration the cluster
 * renders, and proves the window it sends is the one Loki answers for:
 *
 * - with lines 2h and 10m old, the window from 3h to 1h ago returns only the old line, which a
 *   `since=1h` query could not;
 * - a 31-day window is accepted (the cluster's Loki sets `max_query_length: 0`);
 * - a lone line stamped two hours ago is readable within about six minutes without a flush.
 */
class LokiWindowIntegrationTest : BaseKoinTest() {
    private companion object {
        const val TENANT = "acme"
        const val CLUSTER = "window-x"
        const val OLD_LINE = "line from two hours ago"
        const val RECENT_LINE = "line from ten minutes ago"
        const val LOGQL = """{cluster="$CLUSTER"}"""
        const val LIMIT = 100
        const val NANOS_PER_MILLI = 1_000_000L
        val POLL_TIMEOUT: Duration = Duration.ofSeconds(30)
        val POLL_INTERVAL: Duration = Duration.ofMillis(250)
        const val LATE_SOURCE = "late"
        const val LATE_LINE = "lone line from two hours ago"
        const val LATE_LOGQL = """{cluster="$CLUSTER",source="$LATE_SOURCE"}"""
        val IDLE_FLUSH_TIMEOUT: Duration = Duration.ofMinutes(7)
        val IDLE_FLUSH_INTERVAL: Duration = Duration.ofSeconds(5)
    }

    private val docker = DockerClientFactory.instance().client()
    private val bucket = "loki-window-${UUID.randomUUID().toString().take(8)}"
    private val volume = "loki-window-${UUID.randomUUID().toString().take(8)}"
    private var loki: GenericContainer<*>? = null

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single {
                    mock<ClusterStateManager>().also {
                        whenever(it.load()).thenReturn(ClusterState(name = "loki-window"))
                    }
                }
                single { TemplateService(get()) }
            },
        )

    @BeforeEach
    fun startLoki() {
        SharedLocalStack.createBucket(bucket)
        docker.createVolumeCmd().withName(volume).exec()
        val rendered = LokiManifestBuilder(getKoin().get()).buildConfigMap().data.getValue(LokiManifestBuilder.CONFIG_FILE)
        loki =
            ObservabilityBackends.startLoki(
                ObservabilityBackends.lokiConfig(rendered),
                volume,
                bucket,
                "loki",
                LokiIngester(TENANT, CLUSTER),
            )
    }

    @AfterEach
    fun stop() {
        loki?.stop()
        runCatching { docker.removeVolumeCmd(volume).exec() }
    }

    private fun service(): DefaultLokiQueryService {
        val container = checkNotNull(loki) { "Loki is not started" }
        return DefaultLokiQueryService(
            ContainerObservabilityHttp(TENANT) { port -> ObservabilityBackends.baseUrl(container, port) },
        )
    }

    /** Pushes one [line] stamped [at] into the cluster's stream. */
    private fun push(
        line: String,
        at: Instant,
        source: String = "cassandra",
    ) {
        val container = checkNotNull(loki) { "Loki is not started" }
        val nanos = ChronoUnit.MILLIS.between(Instant.EPOCH, at) * NANOS_PER_MILLI
        val body =
            """
            {"resourceLogs":[{"resource":{"attributes":[
              {"key":"cluster","value":{"stringValue":"$CLUSTER"}},
              {"key":"source","value":{"stringValue":"$source"}}]},
             "scopeLogs":[{"logRecords":[{"timeUnixNano":"$nanos","body":{"stringValue":"$line"}}]}]}]}
            """.trimIndent()
        val response =
            ObservabilityBackends.send(
                HttpRequest
                    .newBuilder(URI("${ObservabilityBackends.baseUrl(container, Constants.K8s.LOKI_HTTP_PORT)}/otlp/v1/logs"))
                    .header("Content-Type", "application/json")
                    .header(Constants.Observability.TENANT_HEADER, TENANT)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(),
            )
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(204)
    }

    /**
     * Asks the ingester to write every chunk it holds to the store, so the old line is where a
     * cluster keeps a line that old. Until its chunk is flushed, Loki answers only the recent line
     * for these windows, and the timer flush (`max_chunk_age`, checked every 30s after a random
     * start delay) can land after a 30s poll gives up.
     */
    private fun flush() {
        val container = checkNotNull(loki) { "Loki is not started" }
        val response =
            ObservabilityBackends.send(
                HttpRequest
                    .newBuilder(URI("${ObservabilityBackends.baseUrl(container, Constants.K8s.LOKI_HTTP_PORT)}/flush"))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build(),
            )
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(204)
    }

    /** The lines of [window], once Loki returns at least [expected] of them. */
    private fun linesOnceAtLeast(
        window: TimeWindow,
        expected: Int,
    ): List<String> =
        pollUntilOrThrow(
            what = "$expected lines in $window",
            timeout = POLL_TIMEOUT,
            interval = POLL_INTERVAL,
            done = { lines: List<String> -> lines.size >= expected },
        ) { service().query(LOGQL, window, LIMIT).getOrThrow() }

    @Test
    fun `a window that ends an hour ago returns the old line only, and a 31-day window is accepted`() {
        val now = Instant.now()
        // Oldest first: Loki rejects a line far behind the newest of its stream.
        push(OLD_LINE, now.minus(Duration.ofHours(2)))
        push(RECENT_LINE, now.minus(Duration.ofMinutes(10)))
        flush()
        val everything = linesOnceAtLeast(TimeWindow(now.minus(Duration.ofHours(3)), now.plusSeconds(60)), 2)
        assertThat(everything).anyMatch { it.endsWith(OLD_LINE) }.anyMatch { it.endsWith(RECENT_LINE) }

        val older = service().query(LOGQL, TimeWindow(now.minus(Duration.ofHours(3)), now.minus(Duration.ofHours(1))), LIMIT).getOrThrow()

        assertThat(older).hasSize(1)
        assertThat(older.single()).endsWith(OLD_LINE)

        val month = service().query(LOGQL, TimeWindow(now.minus(Duration.ofDays(31)), now.plusSeconds(60)), LIMIT)

        assertThat(month.getOrThrow()).hasSize(2)
    }

    /**
     * Loki's ingester answers only within the store look-back (1h29m with the rendered config), so
     * a line two hours old is read from S3. Its stream holds no other line, so the chunk is not
     * full and no timer flushes it; only `chunk_idle_period: 5m` writes it. Nothing here calls
     * /flush. Right after the push the line is not returned, because it is past the store look-back
     * and its chunk is not written yet; it must then appear within about six minutes (issue 1363).
     */
    @Test
    fun `a lone line stamped two hours ago is readable within about six minutes without a flush`() {
        val now = Instant.now()
        push(LATE_LINE, now.minus(Duration.ofHours(2)), LATE_SOURCE)
        val window = TimeWindow(now.minus(Duration.ofHours(3)), now.plusSeconds(60))

        val immediately = service().query(LATE_LOGQL, window, LIMIT).getOrThrow()

        assertThat(immediately)
            .describedAs("the line is past the store look-back, so Loki cannot answer it before its chunk is flushed")
            .isEmpty()

        val lines =
            pollUntilOrThrow(
                what = "the lone old line in the last 3h",
                timeout = IDLE_FLUSH_TIMEOUT,
                interval = IDLE_FLUSH_INTERVAL,
                done = { found: List<String> -> found.isNotEmpty() },
            ) { service().query(LATE_LOGQL, window, LIMIT).getOrThrow() }

        assertThat(lines.single()).endsWith(LATE_LINE)
    }
}
