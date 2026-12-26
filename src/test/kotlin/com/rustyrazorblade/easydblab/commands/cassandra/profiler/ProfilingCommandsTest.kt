package com.rustyrazorblade.easydblab.commands.cassandra.profiler

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.commands.cassandra.Cassandra
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.profiling.DesiredProfilingState
import com.rustyrazorblade.easydblab.profiling.ProfilingConfig
import com.rustyrazorblade.easydblab.profiling.ProfilingConstants
import com.rustyrazorblade.easydblab.profiling.ProfilingEffectiveState
import com.rustyrazorblade.easydblab.services.CassandraProfilingService
import com.rustyrazorblade.easydblab.services.HostOperationsService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import picocli.CommandLine
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * Tests for the `cassandra profile` command group.
 *
 * [CassandraProfilingService] is mocked — these tests are about what the commands decide before and
 * around the SSH round-trip: rejecting reserved arguments before touching a node, assembling the
 * desired-state document, scoping to the right hosts, and surfacing node-reported failures as typed
 * events. The service's own command spelling is covered by its own test.
 */
class ProfilingCommandsTest : BaseKoinTest() {
    private lateinit var profilingService: CassandraProfilingService
    private lateinit var clusterStateManager: ClusterStateManager
    private val emitted = mutableListOf<Event>()

    /** A redirect target whose base host differs from the control node, so the two URLs are distinct. */
    private val redirect = TelemetryRedirect.fromBaseHost("10.9.9.9")

    /** The control node's private IP, which local mode would put in the Pyroscope URL. */
    private val controlNodePrivateIp = "10.0.1.5"

    private val hosts =
        mapOf(
            ServerType.Control to
                listOf(
                    ClusterHost(
                        publicIp = "54.0.0.1",
                        privateIp = "10.0.1.5",
                        alias = "control0",
                        availabilityZone = "us-west-2a",
                    ),
                ),
            ServerType.Database to
                listOf(
                    ClusterHost(
                        publicIp = "54.1.2.3",
                        privateIp = "10.0.1.100",
                        alias = "db0",
                        availabilityZone = "us-west-2a",
                    ),
                    ClusterHost(
                        publicIp = "54.1.2.4",
                        privateIp = "10.0.1.101",
                        alias = "db1",
                        availabilityZone = "us-west-2b",
                    ),
                ),
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single {
                    mock<ClusterStateManager>().also {
                        whenever(it.load()).thenReturn(
                            ClusterState(
                                name = "test-cluster",
                                clusterId = "abc123",
                                hosts = hosts,
                            ),
                        )
                        whenever(it.exists()).thenReturn(true)
                    }
                }
                single { HostOperationsService(get()) }
                single<CassandraProfilingService> { mock<CassandraProfilingService>().also { profilingService = it } }
            },
        )

    @BeforeEach
    fun setup() {
        profilingService = getKoin().get()
        clusterStateManager = getKoin().get()
        // The service never returns "no answer" for this read — an unconfigured node is a value.
        whenever(profilingService.readDesiredState(any())).thenReturn(DesiredProfilingState.Unconfigured)
        emitted.clear()
        getKoin().get<EventBus>().addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    emitted += envelope.event
                }

                override fun close() = Unit
            },
        )
    }

    /** Reloads state as a telemetry-redirect cluster, so profiler commands see [redirect]. */
    private fun useRedirectState() {
        whenever(clusterStateManager.load()).thenReturn(
            ClusterState(
                name = "test-cluster",
                clusterId = "abc123",
                hosts = hosts,
                initConfig = InitConfig(target = AwsInitConfig(), telemetryRedirect = redirect),
            ),
        )
    }

    /**
     * Reloads state as a cluster in tenant `acme`. The default tenant is also [ProfilingConfig]'s
     * fallback, so only a non-default tenant shows that the command wrote the cluster's tenant.
     */
    private fun useTenantState() {
        whenever(clusterStateManager.load()).thenReturn(
            ClusterState(
                name = "test-cluster",
                clusterId = "abc123",
                hosts = hosts,
                initConfig = InitConfig(target = AwsInitConfig(), tenant = "acme"),
            ),
        )
    }

    private fun capturedConfigs(): List<ProfilingConfig> {
        val captor = argumentCaptor<ProfilingConfig>()
        verify(profilingService, org.mockito.kotlin.atLeastOnce()).writeDesiredState(any(), captor.capture())
        return captor.allValues
    }

    // --- command naming ------------------------------------------------------

    @Test
    fun `both the command name and its legacy alias route to the same subcommand`() {
        // The group was renamed from `profiler` to `profile`, and the old spelling is still in
        // operator muscle memory, in scripts and in every lab plan written before the rename. An
        // alias that silently stopped resolving would fail those with "Unmatched argument".
        val cassandra = CommandLine(Cassandra())

        val viaName = cassandra.parseArgs("profile", "status").subcommand().subcommand()
        val viaAlias = cassandra.parseArgs("profiler", "status").subcommand().subcommand()

        assertThat(viaName.commandSpec().userObject()).isInstanceOf(ProfilingStatus::class.java)
        assertThat(viaAlias.commandSpec().userObject())
            .describedAs("the alias must reach the same command, not a second registration")
            .isSameAs(viaName.commandSpec().userObject())
    }

    @Test
    fun `every profiling subcommand is reachable under both spellings`() {
        val cassandra = CommandLine(Cassandra())
        val verbs = listOf("start", "stop", "status", "fetch", "flamegraph")

        verbs.forEach { verb ->
            val underName = cassandra.parseArgs("profile", verb).subcommand().subcommand()
            val underAlias = cassandra.parseArgs("profiler", verb).subcommand().subcommand()

            assertThat(underAlias.commandSpec().userObject())
                .describedAs("`cassandra profiler %s` must resolve to `cassandra profile %s`", verb, verb)
                .isSameAs(underName.commandSpec().userObject())
        }
    }

    // --- start ---------------------------------------------------------------

    @Test
    fun `start rejects a reserved argument before contacting any node`() {
        val command = ProfilingStart()
        command.asprofArgs = listOf("-e", "cpu", "-f", "/tmp/mine.jfr")

        assertThatThrownBy { command.execute() }
            .hasMessageContaining("-f")
            .hasMessageContaining("--loop")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start rejects a reserved argument smuggled after a comma`() {
        val command = ProfilingStart()
        command.asprofArgs = listOf("-e", "cpu,file=/tmp/elsewhere.jfr")

        assertThatThrownBy { command.execute() }.hasMessageContaining("file=/tmp/elsewhere.jfr")
        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses the wall-clock batching switch and explains the corruption`() {
        // asprof rejected --nobatch itself at 4.3 and accepts it at 4.5, so the guard has to live
        // here now. The message must describe the event-type change, not the output plumbing.
        val command = ProfilingStart()
        command.asprofArgs = listOf("-e", "wall", "--nobatch")

        assertThatThrownBy { command.execute() }
            .hasMessageContaining("--nobatch")
            .hasMessageContaining("jdk.ExecutionSample")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses a CPU event beside wall-clock sampling before any node is written`() {
        val command = ProfilingStart()
        command.asprofArgs = listOf("-e", "cpu", "--wall", "10ms")

        assertThatThrownBy { command.execute() }
            .hasMessageContaining("'--wall 10ms' records wall-clock samples")
            .hasMessageContaining("'-e cpu'")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses a negative retention window, which the node would reject wholesale`() {
        // The node's reconciler requires a non-negative integer and discards the *entire* document
        // otherwise, so a negative window here would report "profiling enabled" on every node and
        // then never attach, with nothing anywhere saying why.
        val command = ProfilingStart()
        command.retentionMinutes = -5

        assertThatThrownBy { command.execute() }.hasMessageContaining("--retention")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses a zero retention window, which prunes every chunk as it lands`() {
        // Zero passes the node's own validation and sets the prune cutoff to now, so every pass
        // deletes every chunk it just collected — profiling that cannot produce a profile.
        val command = ProfilingStart()
        command.retentionMinutes = 0

        assertThatThrownBy { command.execute() }.hasMessageContaining("--retention")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses a byte ceiling below one byte`() {
        val command = ProfilingStart()
        command.maxBytes = 0

        assertThatThrownBy { command.execute() }.hasMessageContaining("--max-bytes")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses a rotation interval carrying a quote, which would wreck the node's state document`() {
        // The node interpolates this value straight into its effective-state JSON. A quote here
        // produces a document that never parses again, rewritten identically every pass with nothing
        // logged — so `status` answers "unknown" for that node forever and every attach failure,
        // ship failure and rejection on it becomes invisible.
        val command = ProfilingStart()
        command.loopInterval = "30s\""

        assertThatThrownBy { command.execute() }
            .hasMessageContaining("--loop")
            .hasMessageContaining("30s\"")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses a rotation interval that is not an async-profiler duration`() {
        val command = ProfilingStart()
        command.loopInterval = "every minute"

        assertThatThrownBy { command.execute() }.hasMessageContaining("--loop")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses a zero rotation interval`() {
        val command = ProfilingStart()
        command.loopInterval = "0s"

        assertThatThrownBy { command.execute() }.hasMessageContaining("--loop")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start refuses a time-of-day rotation and says what to use instead`() {
        // asprof --loop takes this form, so it is copied straight out of async-profiler's own docs.
        // It rotates once a day, and this tool ships every completed chunk continuously and sizes
        // the completion and upload windows from a fixed interval — so it is a configuration that
        // looks valid and produces no usable profiles. Refusing it silently would be no better than
        // accepting it, hence the assertion on what the message offers.
        val command = ProfilingStart()
        command.loopInterval = "02:30:00"

        assertThatThrownBy { command.execute() }
            .hasMessageContaining("--loop")
            .hasMessageContaining("02:30:00")
            .hasMessageContaining("30s, 5m, 1h")

        verify(profilingService, never()).writeDesiredState(any(), any())
    }

    @Test
    fun `start accepts every rotation interval spelling the node can act on`() {
        // Bare seconds and each unit suffix. Deliberately not asprof's full surface: the hh:mm:ss
        // time of day is refused above.
        val intervals = listOf("30", "30s", "5m", "1h")
        intervals.forEach { interval ->
            val command = ProfilingStart()
            command.loopInterval = interval
            // A day of retention, because the window has to hold the rotation: the default 60
            // minutes is genuinely too short for --loop 1h, which is what the bounds check refuses.
            command.retentionMinutes = 1440
            command.execute()
        }

        // Each run writes to both database nodes, so the intervals repeat; the set is the assertion.
        assertThat(capturedConfigs().map { it.loopInterval }.distinct())
            .containsExactlyInAnyOrderElementsOf(intervals)
    }

    @Test
    fun `start records the desired state built from the options and the cluster`() {
        useTenantState()
        val command = ProfilingStart()
        command.asprofArgs = listOf("-e", "wall", "-i", "10ms")
        command.loopInterval = "30s"
        command.retentionMinutes = 15
        command.maxBytes = 8L * 1024 * 1024

        command.execute()

        val config = capturedConfigs().first()
        assertThat(config.enabled).isTrue()
        assertThat(config.asprofArgs).containsExactly("-e", "wall", "-i", "10ms")
        assertThat(config.loopInterval).isEqualTo("30s")
        assertThat(config.retentionMinutes).isEqualTo(15)
        assertThat(config.maxBytes).isEqualTo(8L * 1024 * 1024)
        assertThat(config.pyroscopeUrl).isEqualTo("http://10.0.1.5:${Constants.K8s.PYROSCOPE_PORT}")
        assertThat(config.clusterName).isEqualTo("test-cluster-abc123")
        assertThat(config.tenant).isEqualTo("acme")
        assertThat(config.updatedAt).isNotEmpty()
    }

    @Test
    fun `start ships profiles to the external Pyroscope on a redirect cluster`() {
        // On a redirect cluster the control node runs no Pyroscope server. Writing the local
        // control-node URL here would silently stop profiles reaching the external stack the
        // cluster was pointed at — the redirect must win.
        useRedirectState()

        ProfilingStart().execute()

        val config = capturedConfigs().first()
        assertThat(config.pyroscopeUrl).isEqualTo(redirect.profiles)
        assertThat(config.pyroscopeUrl)
            .describedAs("a redirect cluster must not profile-ship to the control node")
            .doesNotContain(controlNodePrivateIp)
    }

    @Test
    fun `start applies to every Cassandra node by default`() {
        ProfilingStart().execute()

        val targeted = argumentCaptor<Host>()
        verify(profilingService, org.mockito.kotlin.times(2)).writeDesiredState(targeted.capture(), any())
        assertThat(targeted.allValues.map { it.alias }).containsExactly("db0", "db1")
    }

    @Test
    fun `start applies only to the selected nodes`() {
        val command = ProfilingStart()
        command.hosts.hostList = "db1"

        command.execute()

        val targeted = argumentCaptor<Host>()
        verify(profilingService).writeDesiredState(targeted.capture(), any())
        assertThat(targeted.firstValue.alias).isEqualTo("db1")
    }

    @Test
    fun `start defaults to CPU profiling`() {
        ProfilingStart().execute()

        assertThat(capturedConfigs().first().asprofArgs).isEqualTo(ProfilingConstants.DEFAULT_ASPROF_ARGS)
    }

    @Test
    fun `start records the event of the arguments in the desired state`() {
        ProfilingStart().apply { asprofArgs = listOf("-e", "wall") }.execute()

        assertThat(capturedConfigs().first().asprofEvent).isEqualTo("wall")
    }

    @Test
    fun `start emits a typed started event per node`() {
        ProfilingStart().execute()

        val started = emitted.filterIsInstance<Event.Profiling.Started>()
        assertThat(started.map { it.host }).containsExactly("db0", "db1")
    }

    // --- stop ----------------------------------------------------------------

    @Test
    fun `stop records an explicit disabled state rather than removing the document`() {
        ProfilingStop().execute()

        val configs = capturedConfigs()
        assertThat(configs).hasSize(2)
        assertThat(configs).allMatch { !it.enabled }
        assertThat(emitted.filterIsInstance<Event.Profiling.Stopped>().map { it.host })
            .containsExactly("db0", "db1")
    }

    @Test
    fun `stop preserves the retention the operator started with`() {
        // Resetting retention to the default on stop would make the reconciler's next pass prune
        // away exactly the profiles the operator stopped in order to collect.
        useTenantState()
        whenever(profilingService.readDesiredState(any())).thenReturn(
            DesiredProfilingState.Configured(
                ProfilingConfig(
                    enabled = true,
                    asprofArgs = listOf("-e", "wall"),
                    asprofEvent = "wall",
                    loopInterval = "30s",
                    retentionMinutes = 600,
                    maxBytes = 42_000_000_000,
                    pyroscopeUrl = "http://10.0.1.5:4040",
                    clusterName = "test-cluster-abc123",
                    updatedAt = "2026-08-24T10:15:30Z",
                    tenant = "someone-else",
                ),
            ),
        )

        ProfilingStop().execute()

        val config = capturedConfigs().first()
        assertThat(config.enabled).isFalse()
        assertThat(config.retentionMinutes).isEqualTo(600)
        assertThat(config.maxBytes).isEqualTo(42_000_000_000)
        assertThat(config.loopInterval).isEqualTo("30s")
        assertThat(config.updatedAt).isNotEqualTo("2026-08-24T10:15:30Z")
        assertThat(config.tenant).describedAs("the cluster's tenant wins over the node document's").isEqualTo("acme")
    }

    @Test
    fun `stop falls back to defaults on a node that was never configured`() {
        useTenantState()
        whenever(profilingService.readDesiredState(any())).thenReturn(DesiredProfilingState.Unconfigured)

        ProfilingStop().execute()

        val config = capturedConfigs().first()
        assertThat(config.enabled).isFalse()
        assertThat(config.retentionMinutes).isEqualTo(ProfilingConstants.DEFAULT_RETENTION_MINUTES)
        assertThat(config.pyroscopeUrl).isEqualTo("http://10.0.1.5:${Constants.K8s.PYROSCOPE_PORT}")
        assertThat(config.clusterName).isEqualTo("test-cluster-abc123")
        assertThat(config.tenant).isEqualTo("acme")

        // Nothing was lost, so nothing to report.
        assertThat(emitted.filterIsInstance<Event.Profiling.DesiredStateUnreadable>()).isEmpty()
    }

    @Test
    fun `stop says so when an unreadable document forces it back to default bounds`() {
        // Falling back here does the very thing this command exists to avoid — resetting retention
        // and the byte ceiling — so it must not happen silently. Otherwise the next reconcile pass
        // prunes to the 60-minute default and the operator has no way to know why.
        whenever(profilingService.readDesiredState(any()))
            .thenReturn(DesiredProfilingState.Unreadable("""{"enabled": true, "asprofArgs": ["-e","cp"""))

        ProfilingStop().execute()

        val warnings = emitted.filterIsInstance<Event.Profiling.DesiredStateUnreadable>()
        assertThat(warnings.map { it.host }).containsExactly("db0", "db1")
        assertThat(warnings.first().retentionMinutes).isEqualTo(ProfilingConstants.DEFAULT_RETENTION_MINUTES)
        assertThat(warnings.first().isError()).isTrue()

        // ...and it still stops, because leaving a profiler attached would be worse.
        assertThat(capturedConfigs()).allMatch { !it.enabled }
    }

    @Test
    fun `stop writes the external Pyroscope URL on a redirect cluster`() {
        // The disabled document still carries a pyroscopeUrl. Defaulting it to the control node on a
        // redirect cluster would point the reconciler's final in-flight chunk at a server that does
        // not exist there.
        useRedirectState()

        ProfilingStop().execute()

        val config = capturedConfigs().first()
        assertThat(config.pyroscopeUrl).isEqualTo(redirect.profiles)
        assertThat(config.pyroscopeUrl).doesNotContain(controlNodePrivateIp)
    }

    // --- status --------------------------------------------------------------

    @Test
    fun `status surfaces shipping failures and rejections as separate typed events`() {
        whenever(profilingService.readEffectiveState(any())).thenReturn(
            ProfilingEffectiveState(
                running = true,
                pid = 4242,
                args = listOf("-e", "cpu"),
                shipFailures = 3,
                chunksRejected = 2,
                lastError = "http_500",
            ),
        )

        ProfilingStatus().execute()

        assertThat(emitted.filterIsInstance<Event.Profiling.ShippingFailed>()).isNotEmpty()
        assertThat(emitted.filterIsInstance<Event.Profiling.ChunksRejected>()).isNotEmpty()
    }

    @Test
    fun `status stays quiet when a node is shipping cleanly`() {
        whenever(profilingService.readEffectiveState(any())).thenReturn(
            ProfilingEffectiveState(running = true, desiredEnabled = true, pid = 4242, args = listOf("-e", "cpu")),
        )

        ProfilingStatus().execute()

        assertThat(emitted.filterIsInstance<Event.Profiling.ShippingFailed>()).isEmpty()
        assertThat(emitted.filterIsInstance<Event.Profiling.ChunksRejected>()).isEmpty()
        assertThat(emitted.filterIsInstance<Event.Profiling.AttachFailed>()).isEmpty()
    }

    @Test
    fun `status reports a node that wants to profile but has nothing attached`() {
        // A node whose reconciler has been failing to attach every 60s for hours must not look
        // identical to one the operator deliberately stopped.
        whenever(profilingService.readEffectiveState(any())).thenReturn(
            ProfilingEffectiveState(
                running = false,
                desiredEnabled = true,
                pid = 4242,
                lastAttachError = "Could not open /tmp/.java_pid4242",
            ),
        )

        ProfilingStatus().execute()

        val failures = emitted.filterIsInstance<Event.Profiling.AttachFailed>()
        assertThat(failures.map { it.host }).containsExactly("db0", "db1")
        assertThat(failures.first().reason).isEqualTo("Could not open /tmp/.java_pid4242")
    }

    @Test
    fun `status blames the missing database process when there is no pid to attach to`() {
        whenever(profilingService.readEffectiveState(any())).thenReturn(
            ProfilingEffectiveState(running = false, desiredEnabled = true, pid = 0),
        )

        ProfilingStatus().execute()

        assertThat(emitted.filterIsInstance<Event.Profiling.AttachFailed>().first().reason)
            .contains("no Cassandra process")
    }

    @Test
    fun `status reports waiting for the database as a wait, not as a failed attach`() {
        // The node's reconciler declined to attach because the database was not yet ready to be
        // signalled — jattach's SIGQUIT kills a JVM that has not installed its handler. That is the
        // normal state for a pass or two after a restart, and it has the same shape on paper as the
        // feature's primary failure mode: enabled, nothing attached.
        whenever(profilingService.readEffectiveState(any())).thenReturn(
            ProfilingEffectiveState(
                running = false,
                desiredEnabled = true,
                pid = 4242,
                attachDeferred = true,
            ),
        )

        ProfilingStatus().execute()

        assertThat(emitted.filterIsInstance<Event.Profiling.AttachDeferred>().map { it.host })
            .containsExactly("db0", "db1")
        assertThat(emitted.filterIsInstance<Event.Profiling.AttachFailed>())
            .describedAs("a node waiting for its database is not a node that cannot attach")
            .isEmpty()
    }

    @Test
    fun `status says nothing is wrong when profiling is deliberately off`() {
        whenever(profilingService.readEffectiveState(any())).thenReturn(
            ProfilingEffectiveState(running = false, desiredEnabled = false, pid = 4242),
        )

        ProfilingStatus().execute()

        assertThat(emitted.filterIsInstance<Event.Profiling.AttachFailed>()).isEmpty()
    }

    // --- status: the report itself -------------------------------------------

    private val db0 = Host(public = "54.1.2.3", private = "10.0.1.100", alias = "db0", availabilityZone = "us-west-2a")

    @Test
    fun `status reports a node that has not reconciled yet as unknown`() {
        // Every node is in this state between cluster-up and the first reconcile pass.
        val report = ProfilingStatus().render(db0, null)

        assertThat(report).contains("db0")
        assertThat(report).contains("unknown")
    }

    @Test
    fun `status reports the user arguments verbatim and the full command as invoked`() {
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(
                    running = true,
                    desiredEnabled = true,
                    pid = 4242,
                    args = listOf("-e", "wall", "-i", "10ms"),
                    loopInterval = "30s",
                ),
            )

        assertThat(report).contains("-e wall -i 10ms")
        assertThat(report)
            .describedAs("the arguments the tool adds are invisible otherwise")
            .contains(
                "asprof start -e wall -i 10ms -o jfr --loop 30s " +
                    "-f ${ProfilingConstants.PROFILE_DIR}/cassandra-%p-%t-e_wall.jfr 4242",
            )
    }

    @Test
    fun `status separates what was asked for from what is attached`() {
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(running = false, desiredEnabled = true, pid = 4242),
            )

        assertThat(report).contains("desired:  enabled")
        assertThat(report).contains("attached: no")
        assertThat(report).contains("(no session attached)")
    }

    @Test
    fun `status explains a node that is waiting for its database rather than leaving a blank`() {
        // Same two lines as the report above — enabled, nothing attached — for a completely
        // different reason. Without the explanation an operator reads a node that has just
        // restarted as one whose profiler is broken.
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(
                    running = false,
                    desiredEnabled = true,
                    pid = 4242,
                    attachDeferred = true,
                    updatedAt = Instant.parse("2026-08-24T12:00:00Z").minusSeconds(20).epochSecond,
                ),
                Instant.parse("2026-08-24T12:00:00Z"),
            )

        assertThat(report).contains("WAITING")
        assertThat(report).contains("attached: no (waiting for the database to become ready)")
        assertThat(report)
            .describedAs("a node that is waiting is not a node whose reconciler has stopped")
            .doesNotContain("STALE")
    }

    @Test
    fun `status puts a dead reconciler ahead of a wait it recorded hours ago`() {
        // Both are true, and only one of them is worth acting on: if the pass that recorded the wait
        // is hours old, the node is not waiting for anything — its reconciler stopped running.
        val now = Instant.parse("2026-08-24T12:00:00Z")
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(
                    running = false,
                    desiredEnabled = true,
                    pid = 4242,
                    attachDeferred = true,
                    updatedAt = now.minusSeconds(9000).epochSecond,
                ),
                now,
            )

        assertThat(report).contains("STALE")
        assertThat(report).doesNotContain("WAITING")
    }

    @Test
    fun `status reports how long ago the node last reconciled`() {
        val now = Instant.parse("2026-08-24T12:00:00Z")
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(
                    running = true,
                    desiredEnabled = true,
                    pid = 4242,
                    updatedAt = now.minusSeconds(20).epochSecond,
                ),
                now,
            )

        assertThat(report).contains("updated:  20s ago")
        assertThat(report)
            .describedAs("a healthy node must not be dressed up as a broken one")
            .doesNotContain("STALE")
    }

    @Test
    fun `status refuses to render a dead reconciler's snapshot as a healthy node`() {
        // The document is rewritten every pass. If the timer is masked, disabled, or the oneshot is
        // being killed at TimeoutStartSec, it stops being rewritten and every field keeps reporting
        // the last healthy pass — attached: yes, and a session age that grows against the current
        // clock exactly as though something were still running.
        val now = Instant.parse("2026-08-24T12:00:00Z")
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(
                    running = true,
                    desiredEnabled = true,
                    pid = 4242,
                    startedAt = now.minusSeconds(9000).epochSecond,
                    updatedAt = now.minusSeconds(8000).epochSecond,
                ),
                now,
            )

        assertThat(report).contains("STALE")
        assertThat(report)
            .describedAs("the age of the snapshot is the operator's evidence, not just a flag")
            .contains("2h13m ago")
        assertThat(report)
            .describedAs("and it must say where to look")
            .contains(ProfilingConstants.TIMER_UNIT)
        assertThat(report).contains("(stale)")
        assertThat(report.lines())
            .describedAs("a two-line banner must not shift the rest of the report sideways")
            .contains("  desired:  enabled")
    }

    @Test
    fun `status does not call a document without a timestamp stale`() {
        // Written by a reconciler that predates updatedAt. Unknown age is not evidence of a fault.
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(running = true, desiredEnabled = true, pid = 4242),
                Instant.parse("2026-08-24T12:00:00Z"),
            )

        assertThat(report).doesNotContain("STALE")
        assertThat(report).contains("updated:  unknown")
    }

    @Test
    fun `status emits a typed event when a node's reconciler has stopped running`() {
        whenever(profilingService.readEffectiveState(any()))
            .thenReturn(
                ProfilingEffectiveState(
                    running = true,
                    desiredEnabled = true,
                    pid = 4242,
                    updatedAt = Instant.now().minusSeconds(7200).epochSecond,
                ),
            )

        ProfilingStatus().execute()

        val stale = emitted.filterIsInstance<Event.Profiling.StateStale>()
        assertThat(stale.map { it.host }).containsExactly("db0", "db1")
        assertThat(stale.first().ageSeconds).isGreaterThanOrEqualTo(7200)
        assertThat(stale.first().expectedIntervalSeconds)
            .isEqualTo(ProfilingConstants.RECONCILE_INTERVAL_SECONDS)
    }

    @Test
    fun `status stays quiet about staleness for a node reconciling normally`() {
        whenever(profilingService.readEffectiveState(any()))
            .thenReturn(
                ProfilingEffectiveState(
                    running = true,
                    desiredEnabled = true,
                    pid = 4242,
                    updatedAt = Instant.now().epochSecond,
                ),
            )

        ProfilingStatus().execute()

        assertThat(emitted.filterIsInstance<Event.Profiling.StateStale>()).isEmpty()
    }

    @Test
    fun `status blames the corrupt document, not the reconcile timer`() {
        // Before the reconciler kept reporting through an unreadable config, this node went silent:
        // the document stopped being rewritten, so `status` called it STALE and sent the operator to
        // check the timer — the one component still working. It now reports every pass and says why
        // it is not acting, and the banner has to say the same thing.
        val now = Instant.parse("2026-08-24T12:00:00Z")
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(
                    running = true,
                    desiredEnabled = true,
                    pid = 4242,
                    configError = "config_unreadable",
                    updatedAt = now.epochSecond,
                ),
                now,
            )

        assertThat(report).contains("CONFIG")
        assertThat(report).contains(ProfilingConstants.DESIRED_STATE_PATH)
        assertThat(report).contains("config_unreadable")
        assertThat(report)
            .describedAs("the operator needs to know shipping and pruning did not stop")
            .contains("shipping and pruning")
        assertThat(report)
            .describedAs("and what to do about it")
            .contains("profile start")
        assertThat(report).doesNotContain("STALE")
        assertThat(report.lines())
            .describedAs("a multi-line banner must not shift the rest of the report sideways")
            .contains("  desired:  enabled")
    }

    @Test
    fun `status does not tell an operator with a corrupt config that the reconciler is dead`() {
        whenever(profilingService.readEffectiveState(any()))
            .thenReturn(
                ProfilingEffectiveState(
                    running = true,
                    desiredEnabled = true,
                    pid = 4242,
                    configError = "config_unreadable",
                    // Old enough to be stale, which is what the previous behaviour keyed on.
                    updatedAt = Instant.now().minusSeconds(7200).epochSecond,
                ),
            )

        ProfilingStatus().execute()

        val unreadable = emitted.filterIsInstance<Event.Profiling.NodeConfigUnreadable>()
        assertThat(unreadable.map { it.host }).containsExactly("db0", "db1")
        assertThat(unreadable.first().reason).isEqualTo("config_unreadable")
        assertThat(emitted.filterIsInstance<Event.Profiling.StateStale>())
            .describedAs("StateStale asserts the reconciler is not running, and this node's is")
            .isEmpty()
    }

    @Test
    fun `status renders what pruning took and why`() {
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(
                    running = true,
                    desiredEnabled = true,
                    pid = 4242,
                    prunedForAge = 40,
                    prunedForSize = 2,
                    updatedAt = Instant.now().epochSecond,
                ),
            )

        assertThat(report).contains("40 for age")
        assertThat(report).contains("2 for size")
        assertThat(report).doesNotContain("never shipped")
    }

    /**
     * The directory is at its byte bound and holds only chunks that may not be deleted, so the node
     * stopped recording. That is neither a failed attach nor a deliberate stop, and it must not read
     * as either.
     */
    @Test
    fun `status renders a node that stopped recording at its size bound`() {
        val report =
            ProfilingStatus().render(
                db0,
                ProfilingEffectiveState(
                    running = false,
                    desiredEnabled = true,
                    pid = 4242,
                    recordingStopped = "size_bound",
                    bytesOnDisk = 3_000,
                    maxBytes = 2_000,
                    updatedAt = Instant.now().epochSecond,
                ),
            )

        assertThat(report).contains("STOPPED:")
        assertThat(report).contains("attached: no (stopped at the size bound)")
        assertThat(report).contains("3000 of 2000 bytes")
    }

    @Test
    fun `status emits a typed event for a node stopped at its size bound, and not an attach failure`() {
        whenever(profilingService.readEffectiveState(any()))
            .thenReturn(
                ProfilingEffectiveState(
                    running = false,
                    desiredEnabled = true,
                    pid = 4242,
                    recordingStopped = "size_bound",
                    bytesOnDisk = 3_000,
                    maxBytes = 2_000,
                    updatedAt = Instant.now().epochSecond,
                ),
            )

        ProfilingStatus().execute()

        val stopped = emitted.filterIsInstance<Event.Profiling.RecordingStoppedAtBound>()
        assertThat(stopped.map { it.host }).containsExactly("db0", "db1")
        assertThat(stopped.first().bytesOnDisk).isEqualTo(3_000)
        assertThat(stopped.first().maxBytes).isEqualTo(2_000)
        assertThat(emitted.filterIsInstance<Event.Profiling.AttachFailed>()).isEmpty()
    }

    // --- fetch ---------------------------------------------------------------

    @Test
    fun `fetch downloads the selected chunks into a per-host directory`() {
        whenever(profilingService.listCompletedChunks(any(), any()))
            .thenReturn(listOf("/p/a.jfr", "/p/b.jfr"))

        val command = ProfilingFetch()
        command.execute()

        val destination = argumentCaptor<File>()
        val fetched = argumentCaptor<List<String>>()
        verify(profilingService, org.mockito.kotlin.times(2))
            .fetchChunks(any(), fetched.capture(), destination.capture())
        assertThat(destination.allValues.map { it.name }).containsExactly("db0", "db1")
        assertThat(destination.allValues.map { it.parentFile })
            .containsOnly(File(context.workingDirectory, ProfilingConstants.LOCAL_DOWNLOAD_DIR))
        assertThat(fetched.firstValue).containsExactly("/p/a.jfr", "/p/b.jfr")
        assertThat(emitted.filterIsInstance<Event.Profiling.ChunksFetched>()).hasSize(2)
    }

    @Test
    fun `fetch refuses a profiles link to a directory outside the workspace and downloads nothing`(
        @TempDir outside: File,
    ) {
        context.workingDirectory.mkdirs()
        Files.createSymbolicLink(
            File(context.workingDirectory, ProfilingConstants.LOCAL_DOWNLOAD_DIR).toPath(),
            outside.toPath(),
        )
        whenever(profilingService.listCompletedChunks(any(), any())).thenReturn(listOf("/p/a.jfr"))

        assertThatThrownBy { ProfilingFetch().execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("inside the workspace")

        verify(profilingService, never()).fetchChunks(any(), any(), any())
        assertThat(outside.list()).isEmpty()
    }

    @Test
    fun `fetch asks each node for the number of chunks the user requested`() {
        // --last is the only control the operator has over how much history comes back; dropping it
        // on the floor would still leave every other fetch assertion passing.
        whenever(profilingService.listCompletedChunks(any(), any())).thenReturn(listOf("/p/a.jfr"))

        val command = ProfilingFetch()
        command.last = 3
        command.execute()

        val targets = argumentCaptor<Host>()
        val last = argumentCaptor<Int>()
        verify(profilingService, org.mockito.kotlin.times(2))
            .listCompletedChunks(targets.capture(), last.capture())
        assertThat(last.allValues).containsExactly(3, 3)
    }

    @Test
    fun `fetch downloads nothing when a node has no completed chunks`() {
        whenever(profilingService.listCompletedChunks(any(), any())).thenReturn(emptyList())

        val command = ProfilingFetch()
        command.execute()

        verify(profilingService, never()).fetchChunks(any(), any(), any())
        assertThat(emitted.filterIsInstance<Event.Profiling.ChunksFetched>()).isEmpty()
    }

    // --- flamegraph ----------------------------------------------------------

    @Test
    fun `flamegraph rejects a converter argument the system supplies, before contacting any node`() {
        val command = ProfilingFlamegraph()
        command.jfrconvArgs = listOf("-o", "collapsed")

        assertThatThrownBy { command.execute() }.hasMessageContaining("-o")
        verify(profilingService, never()).convertToFlamegraph(any(), any(), any(), any())
    }

    @Test
    fun `flamegraph refuses a host directory that links outside the workspace and downloads nothing`(
        @TempDir outside: File,
    ) {
        val profiles = File(context.workingDirectory, ProfilingConstants.LOCAL_DOWNLOAD_DIR).apply { mkdirs() }
        Files.createSymbolicLink(File(profiles, "db0").toPath(), outside.toPath())
        whenever(profilingService.listCompletedChunks(any(), any())).thenReturn(listOf("/p/a.jfr"))
        whenever(profilingService.convertToFlamegraph(any(), any(), any(), any()))
            .thenReturn("/mnt/db1/cassandra/artifacts/flame-db0-1.html")

        assertThatThrownBy { ProfilingFlamegraph().execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("leads outside it through a link")

        verify(profilingService, never()).download(any(), any(), any())
        assertThat(outside.list()).isEmpty()
    }

    @Test
    fun `flamegraph converts all selected chunks on the node and downloads the result`() {
        whenever(profilingService.listCompletedChunks(any(), any()))
            .thenReturn(listOf("/p/a.jfr", "/p/b.jfr"))
        whenever(profilingService.convertToFlamegraph(any(), any(), any(), any()))
            .thenReturn("/mnt/db1/cassandra/artifacts/flame-db0-1.html")

        val command = ProfilingFlamegraph()
        command.jfrconvArgs = listOf("--threads")
        command.execute()

        val chunks = argumentCaptor<List<String>>()
        verify(profilingService, org.mockito.kotlin.times(2))
            .convertToFlamegraph(any(), chunks.capture(), any(), any())
        assertThat(chunks.firstValue).containsExactly("/p/a.jfr", "/p/b.jfr")
        val local = argumentCaptor<Path>()
        verify(profilingService, org.mockito.kotlin.times(2)).download(any(), any(), local.capture())
        val downloads = File(context.workingDirectory, ProfilingConstants.LOCAL_DOWNLOAD_DIR)
        assertThat(local.allValues.map { it.toFile() })
            .containsExactly(
                File(File(downloads, "db0"), "flame-db0-1.html"),
                File(File(downloads, "db1"), "flame-db0-1.html"),
            )
        assertThat(emitted.filterIsInstance<Event.Profiling.FlamegraphCreated>()).hasSize(2)
    }

    @Test
    fun `flamegraph hands the node the requested count, format, and converter arguments`() {
        // "jfrconv arguments pass through untouched" is a headline promise, and the rejection
        // messages tell operators to use --last and --format instead of the reserved arguments.
        // Nothing else in this class proves any of the three leaves the command.
        whenever(profilingService.listCompletedChunks(any(), any())).thenReturn(listOf("/p/a.jfr"))
        whenever(profilingService.convertToFlamegraph(any(), any(), any(), any()))
            .doAnswer { "/mnt/db1/cassandra/artifacts/flame-db0-1.${it.getArgument<String>(2)}" }

        val command = ProfilingFlamegraph()
        command.last = 3
        command.format = "collapsed"
        command.jfrconvArgs = listOf("--threads", "--include", "org.apache.cassandra")
        command.execute()

        val last = argumentCaptor<Int>()
        verify(profilingService, org.mockito.kotlin.times(2)).listCompletedChunks(any(), last.capture())
        assertThat(last.allValues).containsExactly(3, 3)

        val format = argumentCaptor<String>()
        val extraArgs = argumentCaptor<List<String>>()
        verify(profilingService, org.mockito.kotlin.times(2))
            .convertToFlamegraph(any(), any(), format.capture(), extraArgs.capture())
        assertThat(format.firstValue).isEqualTo("collapsed")
        assertThat(extraArgs.firstValue).containsExactly("--threads", "--include", "org.apache.cassandra")

        val local = argumentCaptor<Path>()
        verify(profilingService, org.mockito.kotlin.times(2)).download(any(), any(), local.capture())
        assertThat(local.firstValue.fileName.toString()).endsWith(".collapsed")
    }

    @Test
    fun `flamegraph converts nothing when a node has no completed chunks`() {
        whenever(profilingService.listCompletedChunks(any(), any())).thenReturn(emptyList())

        val command = ProfilingFlamegraph()
        command.execute()

        verify(profilingService, never()).convertToFlamegraph(any(), any(), any(), any())
    }

    @Test
    fun `fetch refuses a chunk count that would pull the whole profile directory`() {
        // --last reaches the node as `head -n <count>`, where a negative count selects everything
        // but the newest chunks rather than nothing, and the failure is a silent bulk download
        // rather than an error.
        val command = ProfilingFetch()
        command.last = -1

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("--last")

        verify(profilingService, never()).listCompletedChunks(any(), any())
    }

    @Test
    fun `flamegraph refuses a chunk count that would convert the whole profile directory`() {
        val command = ProfilingFlamegraph()
        command.last = 0

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("--last")

        verify(profilingService, never()).listCompletedChunks(any(), any())
    }
}
