package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestModules
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.captureStdout
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.ExemplarSeries
import com.rustyrazorblade.easydblab.services.MimirQueryService
import com.rustyrazorblade.easydblab.services.PromQueryResult
import com.rustyrazorblade.easydblab.services.PromSelector
import com.rustyrazorblade.easydblab.services.tracing.FakeSpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.OperationSpans
import com.rustyrazorblade.easydblab.services.tracing.ServiceSpans
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.mimir.MimirSpanMetricsReader
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import java.time.Duration
import java.time.Instant

/**
 * `tracing services` end to end over a fake span-metrics port: what the table and the JSON print,
 * how `--limit` caps the services, and what a failure prints. The clock and zone are fixed.
 */
class TracingServicesTest : BaseKoinTest() {
    private companion object {
        val NOW: Instant = Instant.parse("2026-12-19T18:00:00Z")
        const val DEFAULT_WINDOW_START = "2026-12-19T09:00:00-08:00"
        const val DEFAULT_WINDOW_END = "2026-12-19T10:00:00-08:00"

        /** A service with two operations. */
        val STRESS =
            ServiceSpans(
                "cassandra-easy-stress",
                1200,
                listOf(OperationSpans("read", 800), OperationSpans("write", 400)),
            )

        /** A service with twelve operations, two more than the table shows. */
        val BUSY =
            ServiceSpans(
                "sysbench",
                36,
                ('a'..'l').map { OperationSpans(it.toString(), 3) },
            )
    }

    private val metrics = FakeSpanMetricsReader()

    override fun additionalTestModules(): List<Module> =
        listOf(
            TestModules.fixedTimeModule(),
            module { single<SpanMetricsReader> { metrics } },
        )

    @BeforeEach
    fun seedCluster() {
        getKoin().get<ClusterStateManager>().replace(
            ClusterState(
                name = "test-cluster",
                clusterId = "c1",
                initConfig = InitConfig(target = AwsInitConfig()),
                target = TestProfiles.awsTarget(),
            ),
        )
    }

    private fun services(configure: TracingServices.() -> Unit = {}): String =
        captureStdout { TracingServices().apply(configure).execute() }

    private fun failingServices(configure: TracingServices.() -> Unit = {}): String =
        captureStdout {
            assertThatThrownBy { TracingServices().apply(configure).execute() }.isInstanceOf(CommandFailedException::class.java)
        }

    @Test
    fun `it asks for this cluster over the last hour`() {
        services()

        assertThat(metrics.serviceReads).containsExactly("test-cluster-c1" to TimeWindow(NOW.minusSeconds(3600), NOW))
    }

    @Test
    fun `the table lists each service with its busiest ten operations then how many more`() {
        metrics.services = Result.success(listOf(STRESS, BUSY))
        val spansSent =
            "Spans sent between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END. " +
                "Counts are spans sent, not requests: a producer may sample its traces (the stress job sends 1% of requests)."

        assertThat(services()).isEqualTo(
            """
            |SERVICE / OPERATION    SPANS
            |cassandra-easy-stress   1200
            |  read                   800
            |  write                  400
            |sysbench                  36
            |  a                        3
            |  b                        3
            |  c                        3
            |  d                        3
            |  e                        3
            |  f                        3
            |  g                        3
            |  h                        3
            |  i                        3
            |  j                        3
            |  +2 more
            |
            |All 2 services listed.
            |$spansSent
            |
            """.trimMargin(),
        )
    }

    @Test
    fun `a service with ten operations or fewer prints no more line`() {
        metrics.services = Result.success(listOf(STRESS))

        assertThat(services()).doesNotContain("more\n").doesNotContain("+")
    }

    @Test
    fun `limit caps the services and says how many were left out`() {
        metrics.services = Result.success(listOf(STRESS, BUSY))

        val printed = services { limit = 1 }

        assertThat(printed).contains("cassandra-easy-stress").doesNotContain("sysbench")
        assertThat(printed).contains("1 services listed, 1 more; raise --limit")
    }

    @Test
    fun `limit caps the services in the JSON too`() {
        metrics.services = Result.success(listOf(STRESS, BUSY))

        val printed =
            services {
                limit = 1
                json = true
            }

        assertThat(printed).contains("cassandra-easy-stress").doesNotContain("sysbench")
    }

    @Test
    fun `a limit that is not positive is refused and nothing is read`() {
        val printed = failingServices { limit = 0 }

        assertThat(printed).contains("--limit must be positive")
        assertThat(metrics.serviceReads).isEmpty()
    }

    @Test
    fun `the JSON is the tracing services v1 schema with every operation`() {
        metrics.services = Result.success(listOf(STRESS, BUSY))

        val printed = services { json = true }

        val golden = checkNotNull(javaClass.getResource("services-v1.json")) { "golden file missing" }.readText()
        assertThat(Json.parseToJsonElement(printed)).isEqualTo(Json.parseToJsonElement(golden))
    }

    @Test
    fun `no service prints the source hint, in text`() {
        val printed = services()

        assertThat(printed).contains(NoSpansText.TEXT)
    }

    @Test
    fun `a Mimir failure names Mimir and the window and fails the command`() {
        metrics.services = Result.failure(BackendReadException.BackendError("Mimir", "search", 503, "overloaded", "sum(x)"))

        val printed = failingServices()

        assertThat(
            printed,
        ).contains("Mimir service list of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END failed with status 503: overloaded")
    }

    @Test
    fun `a window under a minute prints the reader's refusal as the one line`() {
        val refusal = MimirSpanMetricsReader(NeverAsked).services("test-cluster-c1", TimeWindow.lastBefore(NOW, Duration.ofSeconds(30)))
        metrics.services = refusal

        val printed = failingServices { window.since = "30s" }

        val message = checkNotNull(refusal.exceptionOrNull()?.message)
        assertThat(message).startsWith("Span counts need a window of at least 1m")
        assertThat(printed.lines()).contains(message)
        assertThat(printed).doesNotContain("failed:")
    }

    /** A Mimir that fails the test when asked, because a window under a minute is refused before any query. */
    private object NeverAsked : MimirQueryService {
        override fun query(
            promql: String,
            at: Instant?,
            timeout: Duration,
        ): Result<List<PromQueryResult>> = error("a window under a minute must not reach Mimir")

        override fun exemplars(
            selector: PromSelector,
            window: TimeWindow,
            timeout: Duration,
        ): Result<List<ExemplarSeries>> = error("a window under a minute must not reach Mimir")
    }
}
