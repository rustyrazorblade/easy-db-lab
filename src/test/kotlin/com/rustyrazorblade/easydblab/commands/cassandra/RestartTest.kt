package com.rustyrazorblade.easydblab.commands.cassandra

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.NodeState
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.services.CassandraService
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.KitHookExecutor
import com.rustyrazorblade.easydblab.services.SidecarService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * `cassandra restart` over the real [ClusterStateManager] on the test workspace's `state.json`, and
 * a [RecordingCassandraService] fake, because Mockito cannot reliably stub a Kotlin `Result`. A
 * [StateReadingHookExecutor] records, for each post-start hook it fires, the running kits that the
 * hook sees in `state.json`.
 */
class RestartTest : BaseKoinTest() {
    private val cassandraService = RecordingCassandraService()
    private val hooks by lazy { StateReadingHookExecutor(stateManager()) }
    private lateinit var mockSidecarService: SidecarService
    private lateinit var outputHandler: BufferedOutputHandler

    private val db0 = dbHost("db0", "10.0.1.1")
    private val db1 = dbHost("db1", "10.0.1.2")

    private val testControlHost =
        ClusterHost(
            publicIp = "54.1.2.5",
            privateIp = "10.0.1.3",
            alias = "control0",
            availabilityZone = "us-west-2a",
            instanceId = "i-control0",
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<CassandraService> { cassandraService }
                single<SidecarService> { mockSidecarService }
                single { HostOperationsService(get()) }
                single<KitHookExecutor> { hooks }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockSidecarService = mock()
        whenever(mockSidecarService.restart(any())).thenReturn(Result.success(Unit))
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler
        stateManager().replace(
            ClusterState(
                name = "test-cluster",
                initConfig = InitConfig(target = AwsInitConfig()),
                target = TestProfiles.awsTarget(),
                hosts =
                    mapOf(
                        ServerType.Database to listOf(db0, db1),
                        ServerType.Control to listOf(testControlHost),
                    ),
                nodes = mutableMapOf("db0" to NodeState("5.0", "17"), "db1" to NodeState("5.0", "17")),
            ),
        )
    }

    @Test
    fun `execute restarts cassandra on every db node`() {
        Restart().execute()

        assertThat(cassandraService.restarted).containsExactlyInAnyOrder("db0", "db1")
    }

    @Test
    fun `execute outputs restart messages`() {
        Restart().execute()

        val output = outputHandler.messages.joinToString("\n")
        assertThat(output).contains("Restarting cassandra service on db0, db1.")
        assertThat(output).contains("cassandra-sidecar restart completed")
    }

    @Test
    fun `restartFromStoppedRecordsCassandraRunning`() {
        assertThat(stateManager().load().runningKits).isEmpty()

        Restart().execute()

        assertThat(stateManager().load().runningKits).contains("cassandra")
    }

    @Test
    fun `restartFiresThePostStartHookForCassandraAfterRecordingIt`() {
        Restart().execute()

        assertThat(hooks.started).containsExactly("cassandra" to setOf("cassandra"))
    }

    @Test
    fun `restartOfAHostSubsetRecordsCassandraAndFiresTheHookAsStartDoes`() {
        val command = Restart()
        command.hosts.hostList = "db0"

        command.execute()

        assertThat(cassandraService.restarted).containsExactly("db0")
        assertThat(stateManager().load().runningKits).contains("cassandra")
        assertThat(hooks.started).containsExactly("cassandra" to setOf("cassandra"))
    }

    @Test
    fun `failedRestartRecordsNothing`() {
        cassandraService.failing += "db1"

        assertThatThrownBy { Restart().execute() }.hasMessageContaining("db1")

        assertThat(stateManager().load().runningKits).doesNotContain("cassandra")
        assertThat(hooks.started).isEmpty()
    }

    @Test
    fun `restartFailsFastNamingNodesWithoutAVersion`() {
        stateManager().update { it.nodes["db1"] = NodeState() }

        assertThatThrownBy { Restart().execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("db1")
            .hasMessageContaining("cassandra use")
            .hasMessageEndingWith("before restarting.")
        val errors = outputHandler.errors.map { it.first }
        assertThat(errors.filter { it.startsWith("No version assigned for node(s): db1.") }).hasSize(1)

        assertThat(cassandraService.restarted).isEmpty()
        assertThat(stateManager().load().runningKits).doesNotContain("cassandra")
        assertThat(hooks.started).isEmpty()
        assertThat(outputHandler.messages.joinToString("\n")).doesNotContain("Restarting cassandra service")
    }

    @Test
    fun `restartFailsFastNamingANodeWhoseVersionHasNoJdk`() {
        stateManager().update { it.nodes["db0"] = NodeState("5.0", "") }

        assertThatThrownBy { Restart().execute() }
            .hasMessageContaining("db0")
            .hasMessageContaining("JDK")

        assertThat(cassandraService.restarted).isEmpty()
        assertThat(stateManager().load().runningKits).doesNotContain("cassandra")
        assertThat(hooks.started).isEmpty()
    }

    @Test
    fun `restartOnlyRequiresVersionsForTheTargetedHosts`() {
        stateManager().update { it.nodes.remove("db1") }
        val command = Restart()
        command.hosts.hostList = "db0"

        command.execute()

        assertThat(cassandraService.restarted).containsExactly("db0")
        assertThat(outputHandler.messages.joinToString("\n")).contains("Restarting cassandra service on db0.")
    }

    private fun stateManager(): ClusterStateManager = getKoin().get()

    private fun dbHost(
        alias: String,
        privateIp: String,
    ) = ClusterHost(
        publicIp = "54.1.2.3",
        privateIp = privateIp,
        alias = alias,
        availabilityZone = "us-west-2a",
        instanceId = "i-$alias",
    )

    /** Records each post-start hook it fires, with the running kits that `state.json` holds then. */
    class StateReadingHookExecutor(
        private val stateManager: ClusterStateManager,
    ) : KitHookExecutor {
        val started: MutableList<Pair<String, Set<String>>> = mutableListOf()

        override fun firePostKitStart(triggeringKit: String) {
            started += triggeringKit to stateManager.load().runningKits.toSet()
        }

        override fun firePostKitStop(triggeringKit: String) = Unit
    }

    /** Records each restarted node; a node in [failing] fails its restart. */
    class RecordingCassandraService : CassandraService {
        val restarted: MutableList<String> = mutableListOf()
        val failing: MutableSet<String> = mutableSetOf()

        override fun start(
            host: Host,
            wait: Boolean,
        ): Result<Unit> = Result.success(Unit)

        override fun stop(host: Host): Result<Unit> = Result.success(Unit)

        override fun restart(host: Host): Result<Unit> =
            when (host.alias) {
                in failing -> Result.failure(IllegalStateException("restart failed on ${host.alias}"))
                else -> Result.success(Unit).also { restarted += host.alias }
            }

        override fun waitForUpNormal(host: Host): Result<Unit> = Result.success(Unit)

        override fun isRunning(host: Host): Result<Boolean> = Result.success(true)
    }
}
