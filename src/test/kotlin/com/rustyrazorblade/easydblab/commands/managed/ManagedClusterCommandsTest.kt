package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.commands.Down
import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.commands.Status
import com.rustyrazorblade.easydblab.commands.Up
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.NetworkMode
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterAccess
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureClusterProvisioning
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureClusterTeardown
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureInfrastructure
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureInitConfig
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureRegionLocation
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureStatusSections
import com.rustyrazorblade.easydblab.services.lifecycle.StatusSection
import com.rustyrazorblade.easydblab.services.lifecycle.TeardownOutcome
import com.rustyrazorblade.easydblab.services.lifecycle.fixtureLifecycleModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.test.get

/**
 * `init`, `up`, `down` and `status` on a managed destination, run through the real executor: the
 * executor loads the active target's module, whose bound [com.rustyrazorblade.easydblab.services.lifecycle.ClusterProvisioning]
 * sends each command down the managed path. The target is a fixture; AWS is bound to throw.
 */
class ManagedClusterCommandsTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> = ManagedWorkspace.modules()

    private var provisionAction: () -> ClusterAccess = { ManagedWorkspace.ACCESS }
    private var teardownOutcome = TeardownOutcome(removed = listOf("cluster lab"), remaining = emptyList())
    private val provisioning = FixtureClusterProvisioning { provisionAction() }
    private val teardown = FixtureClusterTeardown { teardownOutcome }
    private val sections = FixtureStatusSections(listOf(StatusSection("Cluster", listOf("  state: ACTIVE"))))
    private lateinit var executor: DefaultCommandExecutor

    @BeforeEach
    fun declareManagedWorkspace() {
        ManagedWorkspace.declare(
            getKoin(),
            listOf(ManagedWorkspace.plugin { fixtureLifecycleModule(provisioning, teardown, sections) }),
        )
        executor = ManagedWorkspace.executor(getKoin())
    }

    private fun run(command: PicoCommand): Int = executor.executeTopLevel(command)

    private fun state() = get<ClusterStateManager>().load()

    private fun recordInfrastructure(cluster: String) {
        get<ClusterStateManager>().update { it.updateInfrastructure { FixtureInfrastructure(cluster) } }
    }

    private fun initAndUp() {
        assertThat(run(Init().apply { name = "lab" })).isZero()
        provisionAction = {
            recordInfrastructure("lab")
            ManagedWorkspace.ACCESS
        }
        assertThat(run(Up())).isZero()
    }

    @Test
    fun `init records the direct network mode, the target's settings and the profile's location`() {
        assertThat(run(Init().apply { name = "lab" })).isZero()

        val state = state()
        assertThat(state.networkMode).isEqualTo(NetworkMode.Direct)
        assertThat(state.initConfig?.target).isEqualTo(FixtureInitConfig(3, provisioning.requests.single().instanceType))
        assertThat(state.target?.location).isEqualTo(FixtureRegionLocation(ManagedWorkspace.REGION))
        assertThat(provisioning.provisions).isZero()
        val shown = ManagedWorkspace.shown(getKoin())
        assertThat(shown).contains("initialized with 3 database instances")
        assertThat(shown).doesNotContainIgnoringCase("stress")
    }

    @Test
    fun `an up that records the cluster and then fails leaves the record for down`() {
        assertThat(run(Init().apply { name = "lab" })).isZero()
        provisionAction = {
            recordInfrastructure("lab-cluster")
            error("node group failed")
        }

        assertThat(run(Up())).isEqualTo(Constants.ExitCodes.ERROR)

        assertThat(state().target?.infrastructure).isEqualTo(FixtureInfrastructure("lab-cluster"))
        assertThat(WorkspaceKubeconfig.file(context.workingDirectory)).doesNotExist()
    }

    @Test
    fun `a successful up keeps what the target recorded, writes the direct-mode shell tools and backs nothing up`() {
        initAndUp()

        assertThat(state().target?.infrastructure).isEqualTo(FixtureInfrastructure("lab"))
        assertThat(context.workspaceFile(Constants.Proxy.ENV_FILE).readText()).contains("EDL_NETWORK_MODE=direct")
        assertThat(context.workspaceFile("bin").resolve("kubectl")).exists()
        assertThat(WorkspaceKubeconfig.file(context.workingDirectory)).exists()
        val shown = ManagedWorkspace.shown(getKoin())
        assertThat(shown).contains("The cluster is up: ${3 + ManagedWorkspace.EXTRA_READY_NODES} node(s) Ready.")
        assertThat(shown).doesNotContainIgnoringCase("backup")
        assertThat(shown).doesNotContain(ManagedWorkspace.AWS_REACHED)
    }

    @Test
    fun `down that removes everything deletes the kubeconfig and clears the recorded infrastructure`() {
        initAndUp()

        assertThat(run(Down().apply { autoApprove = true })).isZero()

        assertThat(WorkspaceKubeconfig.file(context.workingDirectory)).doesNotExist()
        assertThat(state().target?.infrastructure).isNull()
        assertThat(teardown.requests.map { it.dryRun }).containsExactly(true, false)
    }

    @Test
    fun `down that leaves resources keeps the kubeconfig and the record, and fails naming them`() {
        initAndUp()
        teardownOutcome = TeardownOutcome(removed = listOf("node group"), remaining = listOf("cluster lab: DELETE_FAILED"))

        assertThat(run(Down().apply { autoApprove = true })).isEqualTo(Constants.ExitCodes.ERROR)

        assertThat(WorkspaceKubeconfig.file(context.workingDirectory)).exists()
        assertThat(state().target?.infrastructure).isEqualTo(FixtureInfrastructure("lab"))
        assertThat(ManagedWorkspace.shown(getKoin())).contains("cluster lab: DELETE_FAILED")
    }

    @Test
    fun `down with nothing to remove asks nothing and clears the record`() {
        initAndUp()
        teardownOutcome = TeardownOutcome(removed = emptyList(), remaining = emptyList())

        assertThat(run(Down())).isZero()

        assertThat(state().target?.infrastructure).isNull()
        assertThat(ManagedWorkspace.shown(getKoin())).doesNotContain("Are you sure")
    }

    @Test
    fun `down in a workspace with no state fails saying so and tears nothing down`() {
        assertThat(run(Down().apply { autoApprove = true })).isEqualTo(Constants.ExitCodes.ERROR)

        assertThat(ManagedWorkspace.shown(getKoin())).contains(Event.Teardown.NoManagedClusterState.toDisplayString())
        assertThat(teardown.requests).isEmpty()
    }

    @Test
    fun `status prints the target's sections, then says there is no kubeconfig before up`() {
        assertThat(run(Init().apply { name = "lab" })).isZero()

        val printed = ManagedWorkspace.stdout { assertThat(run(Status())).isZero() }

        assertThat(printed).contains("=== CLUSTER ===\n  state: ACTIVE")
        assertThat(printed).contains("=== NODES ===\n${ManagedNodeList.NO_KUBECONFIG}")
        assertThat(printed.indexOf("=== CLUSTER ===")).isLessThan(printed.indexOf("=== NODES ==="))
    }
}
