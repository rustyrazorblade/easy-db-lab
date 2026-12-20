package com.rustyrazorblade.easydblab.services.tracing.tempo

import com.rustyrazorblade.easydblab.ContainerObservabilityHttp
import com.rustyrazorblade.easydblab.LocalStackS3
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
import com.rustyrazorblade.easydblab.configuration.tempo.TempoManifestBuilder
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceLookup
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import com.rustyrazorblade.easydblab.services.TraceSummary
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Runs [TempoTraceQueryService] against the pinned Tempo ([TempoManifestBuilder.IMAGE]) with the
 * configuration the cluster renders, writing to LocalStack, and decodes every live `/api/search`
 * answer with the production parser. It proves, against the real backend:
 *
 * - a filter returns only its cluster's traces in its tenant, with the span count and the host;
 * - `errorsOnly` finds a trace whose error span is in another service;
 * - the duration bounds, and the attribute typing of design D2 (an int, a string, a numeric-looking
 *   string that only a native query matches);
 * - a native query sees every cluster of its tenant, and no other tenant;
 * - a trace older than the window is not returned;
 * - with an old batch read before a newer trace, `RECENT` with limit 1 returns the new one;
 * - an 8-day window is accepted (`query_frontend.search.max_duration: 0`);
 * - a trace read by ID holds every span and parent link, an unknown ID is null, and a window before
 *   the trace is null, with the trace in the live store and once a block holds it.
 *
 * Tempo makes a trace searchable a second or two after its push (`query_frontend.query_end_cutoff: 0`)
 * and silently never indexes a span that started more than 2 minutes before it arrives, so every
 * span starts now, every check polls, and the "older than the window" case uses a window that
 * starts after the first push. One Tempo serves
 * every test: the fixture traces are pushed once and the tests wait until all of them are searchable.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TempoTraceQueryServiceIntegrationTest {
    private companion object {
        /** What a lookup whose window misses the trace may answer: never the trace itself. */
        val NOT_FOUND_IN_WINDOW = arrayOf(TraceLookup.OutsideWindow, TraceLookup.NotFound)
        const val TENANT = "acme"
        const val OTHER_TENANT = "other"
        const val CLUSTER_A = "lab-a"
        const val CLUSTER_B = "lab-b"
        const val SEARCH_SERVICE = "search-svc"
        const val ERROR_ROOT_SERVICE = "err-root"
        const val ERROR_CHILD_SERVICE = "err-child"
        const val DURATION_SERVICE = "dur-svc"
        const val ATTRIBUTE_SERVICE = "attr-svc"
        const val WINDOW_SERVICE = "window-svc"
        const val ORDER_SERVICE = "order-svc"
        const val LIMIT = 100
        const val OLD_BATCH = 5
        const val RECENT_ROUNDS = 3
        const val BLOCKS_CUT = "tempo_live_store_blocks_cut_total"

        /** Starts with zeros, which Tempo strips from the ID it returns. */
        const val TRACE_A = "00000000a1a1a1a1a1a1a1a1a1a1a1a1"
        const val TRACE_B = "b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0"
        const val TRACE_OTHER_TENANT = "c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0"
        const val TRACE_ERROR = "e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1e1"
        const val TRACE_NO_ERROR = "e2e2e2e2e2e2e2e2e2e2e2e2e2e2e2e2"
        const val TRACE_SHORT = "d1d1d1d1d1d1d1d1d1d1d1d1d1d1d1d1"
        const val TRACE_LONG = "d2d2d2d2d2d2d2d2d2d2d2d2d2d2d2d2"
        const val TRACE_ATTRIBUTES = "f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1f1"
        const val TRACE_EARLY = "1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a"
        const val TRACE_LATE = "1b1b1b1b1b1b1b1b1b1b1b1b1b1b1b1b"
        const val TRACE_NEW = "0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"
        const val TRACE_FILLER = "0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c0c"
        const val FILLER_SERVICE = "filler-svc"

        /** A 3-service trace read back by ID; it starts with zeros, which a base64 ID keeps. */
        const val TRACE_TREE = "0000f0f0f0f0f0f0f0f0f0f0f0f0f0f0"
        const val TRACE_UNKNOWN = "99999999999999999999999999999999"
        const val TREE_ROOT_SERVICE = "tree-root"
        const val TREE_MID_SERVICE = "tree-mid"
        const val TREE_LEAF_SERVICE = "tree-leaf"
        const val TREE_ROOT = "f000000000000001"
        const val TREE_MID = "f000000000000002"
        const val TREE_LEAF = "f000000000000003"

        val SEARCHABLE_WITHIN: Duration = Duration.ofSeconds(90)
        val BLOCK_CUT_WITHIN: Duration = Duration.ofMinutes(2)
        val CUT_POLL: Duration = Duration.ofMillis(250)
        val POLL: Duration = Duration.ofSeconds(2)
        val SHORT: Duration = Duration.ofMillis(1)
        val LONG: Duration = Duration.ofMillis(300)
        val DURATION_BOUND: Duration = Duration.ofMillis(100)

        fun oldTrace(index: Int): String = "0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0$index"
    }

    private val docker = DockerClientFactory.instance().client()
    private val bucket = "tempo-search-${UUID.randomUUID().toString().take(8)}"
    private val volume = "tempo-search-${UUID.randomUUID().toString().take(8)}"
    private lateinit var tempo: GenericContainer<*>
    private lateinit var firstPush: Instant

    @BeforeAll
    fun startTempoAndPushFixtures() {
        SharedLocalStack.createBucket(bucket)
        docker.createVolumeCmd().withName(volume).exec()
        val clusterState = mock<ClusterStateManager>().also { whenever(it.load()).thenReturn(ClusterState(name = "tempo-search")) }
        val rendered = TempoManifestBuilder(TemplateService(clusterState)).buildConfigMap().data.getValue("tempo.yaml")
        tempo =
            ObservabilityBackends.startTempo(
                ObservabilityBackends.tempoConfig(rendered),
                volume,
                bucket,
                Constants.Observability.TRACES_ROOT,
                CLUSTER_A,
            )
        firstPush = Instant.now()
        pushFixtures()
        awaitSearchable(
            TENANT,
            setOf(
                TRACE_A,
                TRACE_B,
                TRACE_ERROR,
                TRACE_NO_ERROR,
                TRACE_SHORT,
                TRACE_LONG,
                TRACE_ATTRIBUTES,
                TRACE_EARLY,
                TRACE_TREE,
            ),
        )
        awaitSearchable(OTHER_TENANT, setOf(TRACE_OTHER_TENANT))
    }

    @AfterAll
    fun stopTempo() {
        if (::tempo.isInitialized) tempo.stop()
        runCatching { docker.removeVolumeCmd(volume).exec() }
    }

    private fun service(tenant: String = TENANT) =
        TempoTraceQueryService(ContainerObservabilityHttp(tenant) { port -> ObservabilityBackends.baseUrl(tempo, port) }, Clock.systemUTC())

    /** From five minutes before the first push to a minute from now. */
    private fun window(): TimeWindow = TimeWindow(firstPush.minus(Duration.ofMinutes(5)), Instant.now().plus(Duration.ofMinutes(1)))

    private fun search(
        criteria: TraceCriteria,
        window: TimeWindow = window(),
        limit: Int = LIMIT,
        order: TraceOrder = TraceOrder.ANY,
        tenant: String = TENANT,
    ): List<TraceSummary> =
        service(tenant)
            .search(TraceSearchRequest(criteria, window, limit, order))
            .getOrThrow()
            .traces

    private fun ids(
        criteria: TraceCriteria,
        window: TimeWindow = window(),
    ): List<String> = search(criteria, window).map { it.traceId }

    private fun filter(service: String) = TraceCriteria.Filter(cluster = CLUSTER_A, service = service)

    /** Polls a native search of [tenant] until every trace of [expected] is in it. */
    private fun awaitSearchable(
        tenant: String,
        expected: Set<String>,
    ) {
        val everything = TraceCriteria.Native("""{ resource.cluster = "$CLUSTER_A" || resource.cluster = "$CLUSTER_B" }""")
        pollUntilOrThrow(
            what = "traces $expected searchable in tenant $tenant",
            timeout = SEARCHABLE_WITHIN,
            interval = POLL,
            done = { found: List<String> -> found.containsAll(expected) },
        ) { search(everything, window(), tenant = tenant).map { it.traceId } }
    }

    private fun resource(
        service: String,
        host: String,
        vararg spans: OtlpSpan,
        cluster: String = CLUSTER_A,
    ) = OtlpResource(service, host = host, attributes = mapOf("cluster" to cluster), spans = spans.toList())

    /** A span of [traceId] that starts now and ends [duration] later. */
    private fun span(
        traceId: String,
        spanId: String,
        name: String = "op",
        duration: Duration = SHORT,
        parent: String? = null,
        error: Boolean = false,
        attributes: Map<String, Any> = emptyMap(),
    ) = OtlpSpan(
        traceId = traceId,
        spanId = spanId,
        name = name,
        startNanos = nowNanos(),
        durationNanos = duration.toNanos(),
        parentSpanId = parent,
        error = error,
        attributes = attributes,
    )

    private fun nowNanos(): Long = Instant.now().let { it.epochSecond * 1_000_000_000L + it.nano }

    private fun push(
        spans: OtlpSpans,
        tenant: String = TENANT,
    ) = spans.push(tempo.getMappedPort(ObservabilityBackends.TEMPO_OTLP_HTTP_PORT), tenant, host = tempo.host)

    private fun pushFixtures() {
        push(
            OtlpSpans.of(
                resource(
                    SEARCH_SERVICE,
                    "app0",
                    span(TRACE_A, "a100000000000001"),
                    span(TRACE_A, "a100000000000002", parent = "a100000000000001"),
                ),
                resource(SEARCH_SERVICE, "app1", span(TRACE_B, "b000000000000001"), cluster = CLUSTER_B),
                resource(ERROR_ROOT_SERVICE, "app0", span(TRACE_ERROR, "e100000000000001")),
                resource(ERROR_CHILD_SERVICE, "db0", span(TRACE_ERROR, "e100000000000002", parent = "e100000000000001", error = true)),
                resource(ERROR_ROOT_SERVICE, "app0", span(TRACE_NO_ERROR, "e200000000000001")),
                resource(
                    DURATION_SERVICE,
                    "app0",
                    span(TRACE_SHORT, "d100000000000001", duration = SHORT),
                    span(TRACE_LONG, "d200000000000001", duration = LONG),
                ),
                resource(
                    ATTRIBUTE_SERVICE,
                    "app0",
                    span(TRACE_ATTRIBUTES, "f100000000000001", attributes = mapOf("n" to 42, "s" to "42", "word" to "hello")),
                ),
                resource(WINDOW_SERVICE, "app0", span(TRACE_EARLY, "1a00000000000001")),
                resource(TREE_ROOT_SERVICE, "app0", span(TRACE_TREE, TREE_ROOT, name = "request", duration = LONG)),
                resource(TREE_MID_SERVICE, "app1", span(TRACE_TREE, TREE_MID, name = "query", parent = TREE_ROOT)),
                resource(
                    TREE_LEAF_SERVICE,
                    "db0",
                    span(TRACE_TREE, TREE_LEAF, name = "read", parent = TREE_MID, error = true, attributes = mapOf("rows" to 3)),
                ),
            ),
        )
        push(OtlpSpans.of(resource(SEARCH_SERVICE, "app0", span(TRACE_OTHER_TENANT, "c000000000000001"))), OTHER_TENANT)
    }

    @Test
    fun `a filter returns only its cluster's trace in its tenant, with its span count and host`() {
        val found = search(filter(SEARCH_SERVICE))

        assertThat(found.map { it.traceId }).containsExactly(TRACE_A)
        val trace = found.single()
        assertThat(trace.rootService).isEqualTo(SEARCH_SERVICE)
        assertThat(trace.spanCount).isEqualTo(2)
        assertThat(trace.errorSpanCount).isZero()
        assertThat(trace.hosts).containsExactly("app0")
    }

    @Test
    fun `a host filter keeps the traces of that host only`() {
        assertThat(ids(filter(SEARCH_SERVICE).copy(host = "app0"))).containsExactly(TRACE_A)
        assertThat(ids(filter(SEARCH_SERVICE).copy(host = "db1"))).isEmpty()
    }

    @Test
    fun `errorsOnly finds a trace whose error span is in another service`() {
        val found = search(filter(ERROR_ROOT_SERVICE).copy(errorsOnly = true))

        assertThat(found.map { it.traceId }).containsExactly(TRACE_ERROR)
        assertThat(found.single().errorSpanCount).isEqualTo(1)
        assertThat(found.single().hosts).contains("db0")
        assertThat(ids(filter(ERROR_ROOT_SERVICE))).containsExactlyInAnyOrder(TRACE_ERROR, TRACE_NO_ERROR)
    }

    @Test
    fun `the duration bounds filter on the trace's duration`() {
        assertThat(ids(filter(DURATION_SERVICE).copy(minDuration = DURATION_BOUND))).containsExactly(TRACE_LONG)
        assertThat(ids(filter(DURATION_SERVICE).copy(maxDuration = DURATION_BOUND))).containsExactly(TRACE_SHORT)
    }

    @Test
    fun `an attribute matches on the type it is stored as`() {
        val attributes = filter(ATTRIBUTE_SERVICE)

        assertThat(ids(attributes.copy(attributes = mapOf("n" to "42")))).containsExactly(TRACE_ATTRIBUTES)
        assertThat(ids(attributes.copy(attributes = mapOf("word" to "hello")))).containsExactly(TRACE_ATTRIBUTES)
        // A string attribute that holds 42 is sent unquoted, as an int, and Tempo does not match it.
        assertThat(ids(attributes.copy(attributes = mapOf("s" to "42")))).isEmpty()
        assertThat(ids(TraceCriteria.Native("""{ resource.cluster = "$CLUSTER_A" && ."s" = "42" }""")))
            .containsExactly(TRACE_ATTRIBUTES)
    }

    @Test
    fun `a native query sees every cluster of its tenant and no other tenant`() {
        val found = ids(TraceCriteria.Native("""{ resource.service.name = "$SEARCH_SERVICE" }"""))

        assertThat(found).containsExactlyInAnyOrder(TRACE_A, TRACE_B)
    }

    @Test
    fun `a trace older than the window is not returned`() {
        // Every fixture was pushed at least the searchable delay ago, so this window starts after them.
        val windowStart = Instant.now()
        push(OtlpSpans.of(resource(WINDOW_SERVICE, "app0", span(TRACE_LATE, "1b00000000000001"))))
        val afterFirstPush = { TimeWindow(windowStart, Instant.now().plus(Duration.ofMinutes(1))) }

        val found =
            pollUntilOrThrow(
                what = "the late trace",
                timeout = SEARCHABLE_WITHIN,
                interval = POLL,
                done = { ids: List<String> -> TRACE_LATE in ids },
            ) { ids(filter(WINDOW_SERVICE), afterFirstPush()) }

        assertThat(found).containsExactly(TRACE_LATE)
        assertThat(ids(filter(WINDOW_SERVICE))).contains(TRACE_EARLY)
    }

    @Test
    fun `with older traces read first, the recent order returns the newest trace`() {
        // Tempo's live store reads its head block before any other block, and the head block in the
        // order its traces were written. A search without the most_recent hint keeps the first trace
        // it reads, so with every trace of this test in one head block, the old batch written first,
        // it returns an old trace; only the hint makes it return the newest.
        //
        // A head block is cut once it holds data and a minute has passed since the last cut, so a
        // head that stayed empty longer than that is cut as soon as anything is written to it. A
        // filler trace forces a cut; right after one the head has most of a minute left, and the
        // old batch and the new trace are written within a few seconds of it.
        awaitHeadBlockCut()
        val start = Instant.now()
        val orderWindow = { TimeWindow(start.minusSeconds(1), Instant.now().plus(Duration.ofMinutes(1))) }
        push(OtlpSpans.of(resource(ORDER_SERVICE, "app0", *(1..OLD_BATCH).map { span(oldTrace(it), "0a0000000000000$it") }.toTypedArray())))
        pollUntilOrThrow(
            what = "the old batch",
            timeout = SEARCHABLE_WITHIN,
            interval = CUT_POLL,
            done = { ids: List<String> -> ids.size == OLD_BATCH },
        ) { ids(filter(ORDER_SERVICE), orderWindow()) }
        push(OtlpSpans.of(resource(ORDER_SERVICE, "app0", span(TRACE_NEW, "0b00000000000001"))))
        pollUntilOrThrow(
            what = "the new trace",
            timeout = SEARCHABLE_WITHIN,
            interval = CUT_POLL,
            done = { ids: List<String> -> TRACE_NEW in ids },
        ) { ids(filter(ORDER_SERVICE), orderWindow()) }

        val newest =
            (1..RECENT_ROUNDS).map {
                search(filter(ORDER_SERVICE), orderWindow(), limit = 1, order = TraceOrder.RECENT).map { it.traceId }
            }

        assertThat(newest).allSatisfy { assertThat(it).containsExactly(TRACE_NEW) }
    }

    @Test
    fun `a trace read by ID comes back with every span and its parent links, decoded by the production parser`() {
        val trace = (service().trace(TRACE_TREE, window()).getOrThrow() as? TraceLookup.Found)?.detail

        assertThat(trace?.traceId).isEqualTo(TRACE_TREE)
        assertThat(trace?.partialMessage).isNull()
        assertThat(trace?.spans.orEmpty().map { listOf(it.spanId, it.parentSpanId, it.service, it.operation, it.host, it.cluster) })
            .containsExactlyInAnyOrder(
                listOf(TREE_ROOT, null, TREE_ROOT_SERVICE, "request", "app0", CLUSTER_A),
                listOf(TREE_MID, TREE_ROOT, TREE_MID_SERVICE, "query", "app1", CLUSTER_A),
                listOf(TREE_LEAF, TREE_MID, TREE_LEAF_SERVICE, "read", "db0", CLUSTER_A),
            )
        val leaf = trace?.spans.orEmpty().single { it.spanId == TREE_LEAF }
        assertThat(leaf.error).isTrue()
        assertThat(leaf.attributes).containsEntry("rows", "3")
        assertThat(trace?.spans.orEmpty().filter { it.error }).hasSize(1)
    }

    @Test
    fun `an unknown trace ID is not found`() {
        assertThat(service().trace(TRACE_UNKNOWN, window()).getOrThrow()).isEqualTo(TraceLookup.NotFound)
    }

    @Test
    fun `a window before the trace never finds it, while the trace is in the live store and once it is in a block`() {
        // Tempo returns a trace its live store holds whatever the lookup's window, so the adapter drops
        // a trace with no span in the window. Both windows end before the first push: one minutes
        // before it, one hours before it. Whether Tempo answers a window it does not send to its
        // live store depends on its query settings, so outside the window and not found both pass
        // there; neither is ever the trace.
        val recentBefore = TimeWindow(firstPush.minus(Duration.ofMinutes(10)), firstPush.minus(Duration.ofMinutes(5)))
        val longBefore = TimeWindow(firstPush.minus(Duration.ofHours(3)), firstPush.minus(Duration.ofHours(1)))

        assertThat(service().trace(TRACE_TREE, recentBefore).getOrThrow()).isEqualTo(TraceLookup.OutsideWindow)
        assertThat(service().trace(TRACE_TREE, longBefore).getOrThrow()).isIn(*NOT_FOUND_IN_WINDOW)

        pollUntilOrThrow(
            what = "a block in storage",
            timeout = BLOCK_CUT_WITHIN,
            interval = POLL,
            done = { metas: List<String> -> metas.isNotEmpty() },
        ) { blockMetas() }

        assertThat((service().trace(TRACE_TREE, window()).getOrThrow() as? TraceLookup.Found)?.detail?.spans).hasSize(3)
        assertThat(service().trace(TRACE_TREE, recentBefore).getOrThrow()).isIn(*NOT_FOUND_IN_WINDOW)
        assertThat(service().trace(TRACE_TREE, longBefore).getOrThrow()).isIn(*NOT_FOUND_IN_WINDOW)
    }

    /** Every block's meta.json key under the tenant's traces directory in storage. */
    private fun blockMetas(): List<String> =
        LocalStackS3
            .listKeys(bucket, "${Constants.Observability.TRACES_ROOT}/$TENANT/")
            .filter { it.endsWith("/meta.json") }

    /** Pushes a filler trace and waits until the live store cuts a head block. */
    private fun awaitHeadBlockCut() {
        val before = blocksCut()
        push(OtlpSpans.of(resource(FILLER_SERVICE, "app0", span(TRACE_FILLER, "0c00000000000001"))))
        pollUntilOrThrow(
            what = "a head block cut",
            timeout = BLOCK_CUT_WITHIN,
            interval = CUT_POLL,
            done = { cut: Long -> cut > before },
        ) { blocksCut() }
    }

    @Test
    fun `an eight-day window is accepted`() {
        val eightDays = TimeWindow(Instant.now().minus(Duration.ofDays(8)), Instant.now().plus(Duration.ofMinutes(1)))

        assertThat(ids(filter(SEARCH_SERVICE), eightDays)).containsExactly(TRACE_A)
    }

    /** Tempo's count of live-store head blocks cut, for every reason, from its `/metrics`. */
    private fun blocksCut(): Long =
        ObservabilityBackends
            .get("${ObservabilityBackends.baseUrl(tempo, Constants.K8s.TEMPO_PORT)}/metrics", TENANT)
            .body()
            .lineSequence()
            .filter { it.startsWith("$BLOCKS_CUT{") }
            .sumOf { it.substringAfterLast(' ').toDouble().toLong() }
}
