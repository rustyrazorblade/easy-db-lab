package com.rustyrazorblade.easydblab.configuration.tempo

import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlScalar
import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.YamlTestSupport.keysAt
import com.rustyrazorblade.easydblab.YamlTestSupport.nodeAt
import com.rustyrazorblade.easydblab.YamlTestSupport.scalarAt
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import io.fabric8.kubernetes.api.model.Quantity
import io.fabric8.kubernetes.api.model.ResourceRequirements
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Duration

/**
 * Tests the Tempo configuration and Deployment as rendered by the real [TemplateService].
 *
 * Tempo keeps every block: compaction, which is also what runs retention in Tempo 3, is off for
 * every tenant, and no retention is configured. Blocks are cut every minute, and both
 * write-ahead logs live on the control node's disk so a pod restart does not lose received spans.
 */
class TempoManifestBuilderTest : BaseKoinTest() {
    private lateinit var builder: TempoManifestBuilder

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single {
                    mock<ClusterStateManager>().also {
                        whenever(it.load()).thenReturn(ClusterState(name = "test"))
                    }
                }
                single { TemplateService(get()) }
            },
        )

    @BeforeEach
    fun setup() {
        builder = TempoManifestBuilder(getKoin().get())
    }

    private fun config(): String = builder.buildConfigMap().data.getValue("tempo.yaml")

    @Test
    fun `Tempo runs native multi-tenancy`() {
        assertThat(scalarAt(config(), "multitenancy_enabled")).isEqualTo("true")
    }

    @Test
    fun `compaction, and with it retention, is disabled for every tenant`() {
        assertThat(scalarAt(config(), "overrides", "defaults", "compaction", "compaction_disabled")).isEqualTo("true")
    }

    /** The second guard: if the compaction override is lost, the backend worker still deletes nothing by age. */
    @Test
    fun `the backend worker keeps every block for a century`() {
        assertThat(scalarAt(config(), "backend_worker", "compaction", "block_retention")).isEqualTo("876000h")
    }

    @Test
    fun `the Tempo 2 ingester and compactor blocks are gone`() {
        assertThat(keysAt(config())).doesNotContain("ingester", "compactor")
    }

    @Test
    fun `blocks are cut every minute`() {
        assertThat(scalarAt(config(), "live_store", "max_block_duration")).isEqualTo("1m")
    }

    @Test
    fun `traces are stored under the traces root of the account bucket`() {
        val yaml = config()

        assertThat(scalarAt(yaml, "storage", "trace", "s3", "bucket")).isEqualTo("\${S3_BUCKET}")
        assertThat(scalarAt(yaml, "storage", "trace", "s3", "prefix")).isEqualTo("\${TRACES_S3_PREFIX}")

        val env =
            builder
                .buildDeployment()
                .spec.template.spec.containers[0]
                .env
        val prefix = env.single { it.name == "TRACES_S3_PREFIX" }
        assertThat(prefix.valueFrom.configMapKeyRef.name).isEqualTo("cluster-config")
        assertThat(prefix.valueFrom.configMapKeyRef.key).isEqualTo("traces_s3_prefix")
        assertThat(env.map { it.name }).doesNotContain("CLUSTER_S3_PREFIX")
    }

    @Test
    fun `both write-ahead logs live on the control node's disk`() {
        val yaml = config()
        val traceWal = scalarAt(yaml, "storage", "trace", "wal", "path")
        val liveStoreWal = scalarAt(yaml, "live_store", "wal", "path")

        val pod =
            builder
                .buildDeployment()
                .spec.template.spec
        val mount = pod.containers[0].volumeMounts.single { it.name == "wal" }
        val volume = pod.volumes.single { it.name == "wal" }

        assertThat(volume.emptyDir).isNull()
        assertThat(volume.hostPath.path).isEqualTo(TempoManifestBuilder.DATA_HOST_PATH)
        assertThat(traceWal).startsWith(mount.mountPath + "/")
        assertThat(liveStoreWal).startsWith(mount.mountPath + "/")
        assertThat(traceWal).isNotEqualTo(liveStoreWal)
    }

    @Test
    fun `a received trace reaches the WAL within about two seconds`() {
        // Tempo 3.0.3 defaults (5s idle, checked every 5s, 30s live) left a pushed trace in memory
        // for up to 10s, and a kill in that window lost it.
        val yaml = config()

        assertThat(scalarAt(yaml, "live_store", "flush_check_period")).isEqualTo("1s")
        assertThat(scalarAt(yaml, "live_store", "max_trace_idle")).isEqualTo("1s")
        assertThat(scalarAt(yaml, "live_store", "max_trace_live")).isEqualTo("10s")
    }

    @Test
    fun `a search window of any length is accepted`() {
        // Tempo 3.0.3 refuses a search over 168h with a 400 (query_frontend.search.max_duration).
        assertThat(scalarAt(config(), "query_frontend", "search", "max_duration")).isEqualTo("0")
    }

    @Test
    fun `a search ends where it asks to, not 30s before now`() {
        // Tempo 3.0.3 moves a search end later than now-30s back to it (query_frontend.query_end_cutoff).
        assertThat(scalarAt(config(), "query_frontend", "query_end_cutoff")).isEqualTo("0")
    }

    @Test
    fun `every timeout on the search path is 2m, below the CLI's search wait`() {
        // Tempo 3.0.3 stops a search at 30s on each of these.
        val yaml = config()
        val timeouts =
            listOf(
                scalarAt(yaml, "server", "http_server_read_timeout"),
                scalarAt(yaml, "server", "http_server_write_timeout"),
                scalarAt(yaml, "querier", "search", "query_timeout"),
            )

        assertThat(timeouts).containsOnly("2m")
        assertThat(Duration.ofMinutes(2)).isLessThan(Constants.Tracing.SEARCH_TIMEOUT)
    }

    @Test
    fun `the querier's block-job queue holds a trace-by-ID lookup on a tenant of millions of blocks`() {
        // A trace-by-ID lookup with no time range queues one job per tenant block in each of its
        // 49 block shards, 20 shards at once. Tempo 3.0.3's queue of 20000 refused lookups with a
        // 500 on a tenant of about 30000 blocks.
        val queueDepth = scalarAt(config(), "storage", "trace", "pool", "queue_depth")?.toLongOrNull()
        val shardsInFlight = 20L
        val blockShards = 49L
        val tenantBlocks = 2_000_000L

        assertThat(queueDepth).isNotNull().isGreaterThanOrEqualTo(shardsInFlight * tenantBlocks / blockShards)
    }

    @Test
    fun `a trace-by-ID lookup may take as long as a search`() {
        // Tempo 3.0.3 stops the querier's part of a trace-by-ID lookup at 10s; a 30000-block
        // tenant took 9.5s.
        val yaml = config()

        assertThat(scalarAt(yaml, "querier", "trace_by_id", "query_timeout"))
            .isEqualTo(scalarAt(yaml, "querier", "search", "query_timeout"))
            .isEqualTo("2m")
    }

    @Test
    fun `no live-trace count limit discards spans`() {
        // Tempo 3.0.3 defaults to 10000 live traces per tenant and discards every span past it.
        assertThat(scalarAt(config(), "overrides", "defaults", "ingestion", "max_traces_per_user")).isEqualTo("0")
    }

    private fun memory(): ResourceRequirements =
        builder
            .buildDeployment()
            .spec.template.spec.containers
            .single()
            .resources

    private fun bytes(quantity: Quantity?): Long = Quantity.getAmountInBytes(quantity).toLong()

    /** A pod with no limit is BestEffort: the kernel kills it first and Go never learns its budget. */
    @Test
    fun `Tempo has a memory limit and requests no more than it`() {
        val resources = memory()
        val limit = bytes(resources.limits["memory"])
        val request = bytes(resources.requests["memory"])

        assertThat(limit).isEqualTo(Quantity.getAmountInBytes(Quantity(TempoManifestBuilder.MEMORY_LIMIT)).toLong())
        assertThat(request).isPositive().isLessThanOrEqualTo(limit)
        assertThat(resources.limits).doesNotContainKey("cpu")
        assertThat(resources.requests).doesNotContainKey("cpu")
    }

    /** Tempo sets GOMEMLIMIT from its cgroup limit, so the Go collector works to stay under it. */
    @Test
    fun `Tempo sets its Go memory limit from the container limit, below it`() {
        val yaml = config()
        val ratio = scalarAt(yaml, "memory", "automemlimit_ratio")?.toDoubleOrNull()

        assertThat(scalarAt(yaml, "memory", "automemlimit_enabled")).isEqualTo("true")
        assertThat(ratio).isNotNull().isGreaterThan(0.5).isLessThan(1.0)
    }

    /**
     * The live-trace size bound is Tempo's only ingest flow control: past it a push waits for live
     * traces to drain to the WAL instead of growing the heap. At the bound, the process's peak RSS on
     * a real cluster was about ten times the live-trace bytes (blocks being built, decoded pushes).
     */
    @Test
    fun `live traces are bounded far below the memory limit`() {
        val liveBytes = scalarAt(config(), "live_store", "max_live_traces_bytes")?.toLongOrNull() ?: 0L
        val limit = bytes(memory().limits["memory"])
        val measuredPeakToLiveBytes = 10

        assertThat(liveBytes).isPositive()
        assertThat(liveBytes * measuredPeakToLiveBytes).isLessThanOrEqualTo(limit)
    }

    @Test
    fun `no trace is discarded for its size`() {
        assertThat(scalarAt(config(), "overrides", "defaults", "global", "max_bytes_per_trace")).isEqualTo("0")
    }

    @Test
    fun `no attribute value is truncated`() {
        // Tempo 3.0.3's distributor truncates attribute values past 2048 bytes by default; a
        // per-tenant override of 0 falls back to it, so only the distributor setting turns it off.
        assertThat(scalarAt(config(), "distributor", "max_attribute_bytes")).isEqualTo("0")
    }

    @Test
    fun `the ingestion rate limit is far above what a test cluster sends`() {
        val yaml = config()
        val tempoDefault = 30_000_000L

        listOf("rate_limit_bytes", "burst_size_bytes").forEach { key ->
            val value = scalarAt(yaml, "overrides", "defaults", "ingestion", key)?.toLongOrNull()
            assertThat(value).describedAs(key).isNotNull().isGreaterThanOrEqualTo(tempoDefault * 10)
        }
    }

    /** The metrics generator, when enabled, writes to Mimir with the tenant of the spans it read. */
    @Test
    fun `the metrics generator remote-writes to Mimir with the tenant header`() {
        val yaml = config()
        val remoteWrite = nodeAt(yaml, "metrics_generator", "storage", "remote_write") as YamlList
        val target = remoteWrite.items.single() as YamlMap

        assertThat(target.get<YamlScalar>("url")?.content).isEqualTo("http://mimir.default.svc.cluster.local:9009/api/v1/push")
        assertThat(scalarAt(yaml, "metrics_generator", "storage", "remote_write_add_org_id_header")).isEqualTo("true")
        assertThat(yaml).doesNotContainIgnoringCase("victoria")
    }

    /** A slow first blocklist poll must not get the container killed by the liveness probe. */
    @Test
    fun `a startup probe gives the first blocklist poll ten minutes before the liveness probe starts`() {
        val container =
            builder
                .buildDeployment()
                .spec.template.spec.containers
                .single()
        val startup = container.startupProbe
        val tenMinutes = 600

        assertThat(startup.httpGet.path).isEqualTo("/ready")
        assertThat(startup.periodSeconds * startup.failureThreshold).isGreaterThanOrEqualTo(tenMinutes)
        assertThat(startup.timeoutSeconds).isBetween(3, 5).isLessThan(startup.periodSeconds)
        assertThat(container.livenessProbe.periodSeconds).isEqualTo(15)
        assertThat(container.livenessProbe.initialDelaySeconds).isEqualTo(30)
    }
}
