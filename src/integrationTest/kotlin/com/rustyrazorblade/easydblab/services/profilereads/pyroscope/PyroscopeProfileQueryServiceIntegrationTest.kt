package com.rustyrazorblade.easydblab.services.profilereads.pyroscope

import com.rustyrazorblade.easydblab.ContainerObservabilityHttp
import com.rustyrazorblade.easydblab.ObservabilityBackends
import com.rustyrazorblade.easydblab.PyroscopeAgentFixture
import com.rustyrazorblade.easydblab.PyroscopeFoldedPush
import com.rustyrazorblade.easydblab.PyroscopeFoldedPush.FoldedStack
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.pyroscope.PyroscopeManifestBuilder
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import com.rustyrazorblade.easydblab.services.ProfileCriteria
import com.rustyrazorblade.easydblab.services.ProfileKind
import com.rustyrazorblade.easydblab.services.ProfileSeries
import com.rustyrazorblade.easydblab.services.Profiler
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.yaml.snakeyaml.Yaml
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Runs [PyroscopeProfileQueryService] against the pinned Pyroscope ([PyroscopeManifestBuilder.SERVER_IMAGE])
 * with the `config.yaml` the cluster renders, writing to LocalStack, through a container-routed
 * `ObservabilityHttp`. It proves, against the real server:
 *
 * - a filter returns only its cluster's sets in its tenant: another cluster of the tenant and the
 *   same cluster in another tenant are excluded, and each exclusion is asserted only after the
 *   excluded data was read back, so an empty answer cannot pass for a working filter;
 * - a set pushed without `hostname` has a null host, and one without `profiler` a null profiler;
 * - a window that ends before the pushes is empty, a window that holds only an earlier push returns
 *   only that push, and a 25-hour window is accepted (`limits.max_query_length: 0`);
 * - the server's own configuration dump (`/api/v1/status/config`) shows both query limits at 0, the
 *   read and client timeouts at 2 minutes and the write timeout at 2m15s, each in the block the
 *   server reads it from;
 * - the pinned Java agent, started with the flags `edl_pyroscope_opts` prints, sends every type ID
 *   the `cpu`, `alloc` and `lock` kinds map, and the type ID of async-profiler's wall mode.
 *
 * Folded pushes carry explicit `from` and `until`, and values are written unquoted (a quoted value
 * is stored with its quotes). A push is queryable within seconds, so every read polls.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PyroscopeProfileQueryServiceIntegrationTest {
    private companion object {
        const val TENANT = "acme"
        const val OTHER_TENANT = "other"
        const val CLUSTER_A = "lab-a"
        const val CLUSTER_B = "lab-b"
        const val AGENT_CLUSTER = "lab-agent"
        const val AGENT_HOST = "agent-host"
        const val SERVICE_A = "svc-a"
        const val SERVICE_NO_HOST = "svc-nohost"
        const val SERVICE_NO_PROFILER = "svc-noprofiler"
        const val SERVICE_B = "svc-b"
        const val SERVICE_OTHER_TENANT = "svc-other-tenant"
        const val SERVICE_EARLY = "svc-early"
        const val AGENT_CPU_SERVICE = "agent-cpu"
        const val AGENT_WALL_SERVICE = "agent-wall"
        const val PYROSCOPE_HOST = "pyroscope.default.svc.cluster.local"
        const val AGENT_PATH = "/usr/local/pyroscope/pyroscope.jar"
        const val KIT_LIB_RESOURCE = "/com/rustyrazorblade/easydblab/configuration/edl-kit-lib.sh"
        const val CPU_EVENT_FLAG = "-Dpyroscope.profiler.event=cpu"
        const val ITIMER_EVENT_FLAG = "-Dpyroscope.profiler.event=itimer"
        const val WALL_EVENT_FLAG = "-Dpyroscope.profiler.event=wall"
        const val WORKLOAD_FILE = "Workload.java"
        const val READ_TIMEOUT_SECONDS = 30L
        const val OPTS_TIMEOUT_SECONDS = 30L
        const val FOLDED_VALUE = 1_000_000L
        const val SECOND_FOLDED_VALUE = 500_000L

        val QUERYABLE_WITHIN: Duration = Duration.ofSeconds(90)
        val AGENT_DATA_WITHIN: Duration = Duration.ofMinutes(4)
        val POLL: Duration = Duration.ofSeconds(2)
        val AGENT_POLL: Duration = Duration.ofSeconds(5)
        val READ: Duration = Duration.ofSeconds(READ_TIMEOUT_SECONDS)
        val AGENT_START: Duration = Duration.ofMinutes(3)

        /** The two limits and the three timeouts the cluster's `config.yaml` sets, by their path in the dump. */
        val ZERO_LIMITS = listOf("limits" to "max_query_length", "limits" to "max_query_lookback")

        /**
         * The running query timeouts. The write timeout is above the client timeout, so Pyroscope's
         * 504 is written before the connection closes. The two server timeouts are twice what
         * `config.yaml` sets: Pyroscope 2.3.1 doubles both when its query frontend runs
         * (`pkg/pyroscope/modules.go`, `initServer`), and the single binary always runs it.
         */
        val QUERY_TIMEOUTS =
            mapOf(
                ("server" to "http_server_read_timeout") to Duration.ofMinutes(2),
                ("server" to "http_server_write_timeout") to Duration.ofMinutes(2).plusSeconds(15),
                ("query_backend" to "client_timeout") to Duration.ofMinutes(2),
            )

        /**
         * A JVM that exercises what the agent's `cpu`, `alloc` and `lock` kinds read: a thread holds a
         * monitor for 50 ms while another waits for it (`mutex`), a thread parks on a `ReentrantLock`
         * held for 50 ms (`block`), and a loop allocates small objects and burns CPU. Each holder
         * sleeps 1 ms after it lets go. Without that sleep the holder takes the lock back at once, the
         * waiter never gets in, and async-profiler records no contended entry: a holder with no gap
         * gave 0 `jdk.JavaMonitorEnter` events in 40 s, and 772 with the gap.
         */
        val WORKLOAD_SOURCE =
            """
            import java.util.concurrent.locks.ReentrantLock;

            public class Workload {
                static final Object MONITOR = new Object();
                static final ReentrantLock LOCK = new ReentrantLock();
                static volatile Object sink;

                static void daemon(Runnable body) {
                    Thread t = new Thread(body);
                    t.setDaemon(true);
                    t.start();
                }

                static void holdMonitor() {
                    while (true) {
                        synchronized (MONITOR) { sleep(50); }
                        sleep(1);
                    }
                }

                static void waitForMonitor() {
                    while (true) {
                        synchronized (MONITOR) { sink = new Object(); }
                    }
                }

                static void holdLock() {
                    while (true) {
                        LOCK.lock();
                        try { sleep(50); } finally { LOCK.unlock(); }
                        sleep(1);
                    }
                }

                static void waitForLock() {
                    while (true) {
                        LOCK.lock();
                        try { sink = new Object(); } finally { LOCK.unlock(); }
                    }
                }

                static void sleep(long millis) {
                    try { Thread.sleep(millis); } catch (InterruptedException e) { throw new RuntimeException(e); }
                }

                public static void main(String[] args) {
                    daemon(Workload::holdMonitor);
                    daemon(Workload::waitForMonitor);
                    daemon(Workload::holdLock);
                    daemon(Workload::waitForLock);
                    long x = 0;
                    while (true) {
                        for (int i = 0; i < 1_000; i++) {
                            sink = new byte[256];
                            x += i * 31L ^ (x >>> 3);
                        }
                        if (x == 42) System.out.println(x);
                    }
                }
            }
            """.trimIndent()
    }

    private val docker = DockerClientFactory.instance().client()
    private val bucket = "pyroscope-query-${UUID.randomUUID().toString().take(8)}"
    private val volume = "pyroscope-query-${UUID.randomUUID().toString().take(8)}"
    private val network: Network = Network.newNetwork()
    private lateinit var pyroscope: GenericContainer<*>
    private lateinit var started: Instant

    @BeforeAll
    fun startPyroscopeAndPushFixtures(
        @TempDir stateDir: Path,
    ) {
        SharedLocalStack.createBucket(bucket)
        docker.createVolumeCmd().withName(volume).exec()
        val clusterState = ClusterStateManager(stateDir.resolve("state.json").toFile(), awsStateFormat())
        clusterState.replace(
            ClusterState(
                name = "pyroscope-query",
                s3Bucket = bucket,
                initConfig = InitConfig(target = AwsInitConfig(), tenant = TENANT),
                target = TestProfiles.awsTarget(SharedLocalStack.region()),
            ),
        )
        val rendered = PyroscopeManifestBuilder(TemplateService(clusterState)).buildServerConfigMap().data.getValue("config.yaml")
        pyroscope = ObservabilityBackends.startPyroscope(ObservabilityBackends.pyroscopeConfig(rendered), volume)
        ObservabilityBackends.attachAsService(pyroscope, network.id, PYROSCOPE_HOST)
        started = Instant.now()
        pushFixtures()
        awaitFixtures()
    }

    @AfterAll
    fun stopPyroscope() {
        if (::pyroscope.isInitialized) pyroscope.stop()
        runCatching { docker.removeVolumeCmd(volume).exec() }
        network.close()
    }

    private fun service(tenant: String = TENANT) =
        PyroscopeProfileQueryService(
            ContainerObservabilityHttp(tenant) { port -> ObservabilityBackends.baseUrl(pyroscope, port) },
        )

    private fun read(
        criteria: ProfileCriteria.Filter,
        window: TimeWindow,
        tenant: String = TENANT,
    ): List<ProfileSeries> = service(tenant).series(criteria, window, READ).getOrThrow()

    /** From five minutes before the fixtures were pushed to a minute from now. */
    private fun recent(): TimeWindow = TimeWindow(started.minus(Duration.ofMinutes(5)), Instant.now().plus(Duration.ofMinutes(1)))

    /** A window that holds the early push and nothing pushed at the start. */
    private fun earlyWindow(): TimeWindow = TimeWindow(started.minus(Duration.ofMinutes(45)), started.minus(Duration.ofMinutes(35)))

    private fun cpuSeries(
        service: String,
        host: String?,
        profiler: Profiler?,
    ) = ProfileSeries(service, host, profiler, ProfileKind.CPU, PyroscopeTypes.CPU)

    private fun push(
        service: String,
        labels: Map<String, String>,
        tenant: String = TENANT,
        from: Instant = started.minusSeconds(30),
    ) = PyroscopeFoldedPush(
        service = service,
        labels = labels,
        stacks =
            listOf(
                FoldedStack(listOf("main", "run", "work"), FOLDED_VALUE),
                FoldedStack(listOf("main", "run", "idle"), SECOND_FOLDED_VALUE),
            ),
        from = from,
        until = from.plusSeconds(10),
    ).push(pyroscope.getMappedPort(PyroscopeManifestBuilder.SERVER_PORT), tenant, pyroscope.host)

    private fun pushFixtures() {
        push(SERVICE_A, mapOf("cluster" to CLUSTER_A, "hostname" to "db1", "profiler" to "asprof"))
        push(SERVICE_NO_HOST, mapOf("cluster" to CLUSTER_A, "profiler" to "ebpf"))
        push(SERVICE_NO_PROFILER, mapOf("cluster" to CLUSTER_A, "hostname" to "db2"))
        push(SERVICE_B, mapOf("cluster" to CLUSTER_B, "hostname" to "db1", "profiler" to "asprof"))
        push(SERVICE_OTHER_TENANT, mapOf("cluster" to CLUSTER_A, "hostname" to "db9"), tenant = OTHER_TENANT)
        push(SERVICE_EARLY, mapOf("cluster" to CLUSTER_A, "hostname" to "db1"), from = started.minus(Duration.ofMinutes(40)))
    }

    /** Polls [criteria] until the set of services it reads includes [expected]; returns what it read. */
    private fun awaitServices(
        what: String,
        expected: Set<String>,
        criteria: ProfileCriteria.Filter,
        window: TimeWindow,
        tenant: String = TENANT,
    ): List<ProfileSeries> =
        pollUntilOrThrow(
            what = "$what to be read",
            timeout = QUERYABLE_WITHIN,
            interval = POLL,
            done = { found: List<ProfileSeries> -> found.mapNotNull { it.service }.containsAll(expected) },
        ) { read(criteria, window, tenant) }

    /** Waits until every excluded fixture was read back through the filter that does select it. */
    private fun awaitFixtures() {
        awaitServices("cluster A", setOf(SERVICE_A, SERVICE_NO_HOST, SERVICE_NO_PROFILER), ProfileCriteria.Filter(CLUSTER_A), recent())
        awaitServices("cluster B", setOf(SERVICE_B), ProfileCriteria.Filter(CLUSTER_B), recent())
        awaitServices("the other tenant", setOf(SERVICE_OTHER_TENANT), ProfileCriteria.Filter(CLUSTER_A), recent(), OTHER_TENANT)
        awaitServices("the early push", setOf(SERVICE_EARLY), ProfileCriteria.Filter(CLUSTER_A), earlyWindow())
    }

    @Test
    fun `a filter returns only its cluster's sets in its tenant`() {
        val sets = read(ProfileCriteria.Filter(CLUSTER_A), recent())

        assertThat(sets)
            .containsExactlyInAnyOrder(
                cpuSeries(SERVICE_A, "db1", Profiler.ASPROF),
                cpuSeries(SERVICE_NO_HOST, null, Profiler.EBPF),
                cpuSeries(SERVICE_NO_PROFILER, "db2", null),
            )
    }

    @Test
    fun `another cluster and another tenant are read through their own scope`() {
        assertThat(read(ProfileCriteria.Filter(CLUSTER_B), recent()))
            .containsExactly(cpuSeries(SERVICE_B, "db1", Profiler.ASPROF))
        assertThat(read(ProfileCriteria.Filter(CLUSTER_A), recent(), OTHER_TENANT))
            .containsExactly(cpuSeries(SERVICE_OTHER_TENANT, "db9", null))
    }

    @Test
    fun `a window decides which push is read`() {
        assertThat(read(ProfileCriteria.Filter(CLUSTER_A), earlyWindow()))
            .containsExactly(cpuSeries(SERVICE_EARLY, "db1", null))
        val beforeAll = TimeWindow(started.minus(Duration.ofHours(3)), started.minus(Duration.ofHours(2)))
        assertThat(read(ProfileCriteria.Filter(CLUSTER_A), beforeAll)).isEmpty()
    }

    @Test
    fun `a 25 hour window is accepted`() {
        val window = TimeWindow(Instant.now().minus(Duration.ofHours(25)), Instant.now().plus(Duration.ofMinutes(1)))

        assertThat(read(ProfileCriteria.Filter(CLUSTER_A), window).mapNotNull { it.service })
            .contains(SERVICE_A, SERVICE_EARLY)
    }

    @Test
    fun `the server shows both query limits at zero and the query timeouts the cluster runs with`() {
        val response =
            ObservabilityBackends.get(
                "${ObservabilityBackends.baseUrl(pyroscope, PyroscopeManifestBuilder.SERVER_PORT)}/api/v1/status/config",
                TENANT,
            )
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(HTTP_OK)
        val dump = Yaml().load<Map<String, Any?>>(response.body())

        assertThat(ZERO_LIMITS.associateWith { (block, key) -> goDuration(dump, block, key) })
            .describedAs("query limits in the configuration dump")
            .allSatisfy { _, value -> assertThat(value).isEqualTo(Duration.ZERO) }
        assertThat(QUERY_TIMEOUTS.mapValues { (path, _) -> goDuration(dump, path.first, path.second) })
            .describedAs("query timeouts in the configuration dump")
            .isEqualTo(QUERY_TIMEOUTS)
    }

    /** The duration under [block].[key] of the dump, which Pyroscope writes as a Go duration (`2m0s`). */
    private fun goDuration(
        dump: Map<String, Any?>,
        block: String,
        key: String,
    ): Duration {
        val section = dump[block] as? Map<*, *>
        val text = section?.get(key)?.toString()
        assertThat(text).describedAs("$block.$key in the configuration dump").isNotNull()
        if (text == "0") return Duration.ZERO
        val match = checkNotNull(GO_DURATION.matchEntire(text.orEmpty())) { "$block.$key is not a duration: $text" }
        val (hours, minutes, seconds) = match.destructured
        return Duration
            .ofHours(hours.ifEmpty { "0" }.toLong())
            .plusMinutes(minutes.ifEmpty { "0" }.toLong())
            .plusSeconds(seconds.ifEmpty { "0" }.toLong())
    }

    /**
     * The JVM options `edl_pyroscope_opts` prints for [application], by running that function from the
     * packaged `edl-kit-lib.sh` with bash in [dir], the way a kit's script does. The caller changes
     * the profiler event; nothing else is edited.
     */
    private fun kitAgentFlags(
        dir: Path,
        application: String,
    ): List<String> {
        val lib = dir.resolve("edl-kit-lib.sh")
        Files.write(
            lib,
            checkNotNull(PyroscopeAgentFixture::class.java.getResourceAsStream(KIT_LIB_RESOURCE)) { KIT_LIB_RESOURCE }.readAllBytes(),
        )
        val builder = ProcessBuilder("bash", "-c", ". \"$1\" && edl_pyroscope_opts \"$2\"", "bash", lib.toString(), application)
        builder.environment()["PYROSCOPE_URL"] = "http://$PYROSCOPE_HOST:${PyroscopeManifestBuilder.SERVER_PORT}"
        builder.environment()["TENANT"] = TENANT
        val outputFile = dir.resolve("edl-pyroscope-opts.out").toFile()
        builder.redirectErrorStream(true)
        builder.redirectOutput(outputFile)
        val process = builder.start()
        if (!process.waitFor(OPTS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("edl_pyroscope_opts did not exit within ${OPTS_TIMEOUT_SECONDS}s: ${outputFile.readText()}")
        }
        val output = outputFile.readText()
        check(process.exitValue() == 0) { "edl_pyroscope_opts failed: $output" }
        return output.trim().split(" ").filter { it.isNotEmpty() }
    }

    /** [flags] with the profiler event [from] replaced by [to]; fails when the kit's flags no longer hold [from]. */
    private fun withEvent(
        flags: List<String>,
        from: String,
        to: String,
    ): List<String> {
        assertThat(flags).describedAs("the flags edl_pyroscope_opts prints").contains(from)
        return flags.map { if (it == from) to else it }
    }

    /** The labels the kits write with `edl_patch_pyroscope`, for the agent run. */
    private fun labelsFlag() = "-Dpyroscope.labels=cluster=$AGENT_CLUSTER,hostname=$AGENT_HOST,profiler=asprof"

    /** Runs the workload in a JVM with [flags] and returns every series of [application] once [expected] type IDs are in it. */
    private fun agentTypeIds(
        flags: List<String>,
        application: String,
        expected: Set<String>,
    ): Set<String> {
        val jvm =
            PyroscopeAgentFixture.startJvm(network, AGENT_PATH, WORKLOAD_FILE, WORKLOAD_SOURCE, flags + labelsFlag(), AGENT_START)
        try {
            val criteria = ProfileCriteria.Filter(AGENT_CLUSTER, service = application)
            var seen = emptySet<String>()
            return pollUntilOrThrow(
                what = "type IDs $expected in the series of $application",
                timeout = AGENT_DATA_WITHIN,
                interval = AGENT_POLL,
                timeoutException = { message, cause ->
                    IllegalStateException(
                        "$message; seen: $seen; missing: ${expected - seen}; JVM log:\n${jvm.logs}",
                        cause,
                    )
                },
                done = { ids: Set<String> -> ids.containsAll(expected) },
            ) { read(criteria, recent()).map { it.nativeType }.toSet().also { seen = it } }
        } finally {
            jvm.stop()
        }
    }

    /**
     * Every ID the three kinds read, except outside-TLAB allocation. The agent's async-profiler
     * (4.3.0) samples allocations through JVMTI on JDK 11 and newer and records every sample as
     * `jdk.ObjectAllocationInNewTLAB`; on this JDK 21 image even a 4 MiB array is recorded that
     * way, so the outside-TLAB ID never arrives here. Only async-profiler's TLAB hooks, which it
     * uses on JDK 8, write it.
     */
    @Test
    fun `the Java agent sends every type ID the cpu, alloc and lock kinds read`(
        @TempDir dir: Path,
    ) {
        val flags = withEvent(kitAgentFlags(dir, AGENT_CPU_SERVICE), CPU_EVENT_FLAG, ITIMER_EVENT_FLAG)
        val expected =
            listOf(ProfileKind.CPU, ProfileKind.ALLOC, ProfileKind.LOCK).flatMap { PyroscopeTypes.idsOf(it) }.toSet() -
                PyroscopeTypes.ALLOC_OUTSIDE_TLAB

        val seen = agentTypeIds(flags, AGENT_CPU_SERVICE, expected)

        assertThat(seen.mapNotNull { PyroscopeTypes.kindOf(it) }.toSet())
            .containsAll(listOf(ProfileKind.CPU, ProfileKind.ALLOC, ProfileKind.LOCK))
    }

    @Test
    fun `the Java agent in wall mode sends the type ID that maps to wall`(
        @TempDir dir: Path,
    ) {
        val flags = withEvent(kitAgentFlags(dir, AGENT_WALL_SERVICE), CPU_EVENT_FLAG, WALL_EVENT_FLAG)

        val seen = agentTypeIds(flags, AGENT_WALL_SERVICE, setOf(PyroscopeTypes.WALL))

        assertThat(seen.mapNotNull { PyroscopeTypes.kindOf(it) }).contains(ProfileKind.WALL)
    }
}

private const val HTTP_OK = 200

/** A Go duration as Pyroscope's configuration dump writes it: `2m0s`, `0s`, `1h0m0s`. */
private val GO_DURATION = Regex("(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?")
