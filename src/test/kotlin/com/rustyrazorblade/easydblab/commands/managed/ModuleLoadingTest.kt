package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.services.WorkspaceBinding
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureClusterProvisioning
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureClusterTeardown
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureInfrastructure
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureRegionLocation
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureStatusSections
import com.rustyrazorblade.easydblab.services.lifecycle.fixtureLifecycleModule
import kotlinx.serialization.modules.EmptySerializersModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get

/**
 * The executor loads the command module of the active profile's target, and only that one, once per
 * Koin graph and recorded target, for a command that needs a profile. Which commands go down the managed path follows
 * from it: only a module that binds [com.rustyrazorblade.easydblab.services.lifecycle.ClusterProvisioning] makes one.
 */
class ModuleLoadingTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> = ManagedWorkspace.modules()

    /** A command that needs a set-up profile, and so the active target's module. */
    @RequireProfileSetup
    private class NeedsProfile : PicoBaseCommand() {
        override fun execute() = Unit
    }

    /** A command that needs no profile. */
    private class NeedsNoProfile : PicoBaseCommand() {
        override fun execute() = Unit
    }

    /** What [ActiveMarker] holds: the module that bound it. */
    private data class ActiveMarker(
        val type: String,
    )

    private var activeLoads = 0

    private val active: TargetPlugin =
        ManagedWorkspace.plugin {
            activeLoads++
            module { single { ActiveMarker("managed") } }
        }

    private val other: TargetPlugin =
        ManagedWorkspace.plugin(type = "other", serializers = EmptySerializersModule()) {
            error("the module of a target the profile does not name was loaded")
        }

    private fun runThroughExecutor(
        plugins: List<TargetPlugin>,
        vararg commands: PicoBaseCommand,
    ): List<Int> {
        ManagedWorkspace.declare(getKoin(), plugins)
        val executor = ManagedWorkspace.executor(getKoin())
        return commands.map { executor.executeTopLevel(it) }
    }

    @Test
    fun `only the active target's module loads, and only once per graph`() {
        val exits = runThroughExecutor(listOf(other, active), NeedsProfile(), NeedsProfile())

        assertThat(exits).containsExactly(0, 0)
        assertThat(getKoin().getOrNull<ActiveMarker>()).isEqualTo(ActiveMarker("managed"))
        assertThat(activeLoads).isEqualTo(1)
    }

    @Test
    fun `a session builds the module again when the recorded target changes, and only then`() {
        val builtFor = mutableListOf<Target?>()
        val plugin =
            ManagedWorkspace.plugin { target ->
                builtFor += target
                module { single { ActiveMarker(target?.infrastructure.toString()) } }
            }
        ManagedWorkspace.declare(getKoin(), listOf(plugin))
        val executor = ManagedWorkspace.executor(getKoin())
        val recorded = Target(FixtureRegionLocation(ManagedWorkspace.REGION), FixtureInfrastructure("lab"))

        executor.executeTopLevel(NeedsProfile())
        // As `init` does: bind the workspace to the active profile, then record its target.
        get<WorkspaceBinding>().bind(get<Context>().activeProfile.name, null)
        get<ClusterStateManager>().replace(ClusterState(name = "lab", target = recorded))
        val exits = listOf(executor.executeTopLevel(NeedsProfile()), executor.executeTopLevel(NeedsProfile()))

        assertThat(exits).describedAs { ManagedWorkspace.shown(getKoin()) }.containsExactly(0, 0)
        assertThat(builtFor).containsExactly(null, recorded)
        assertThat(getKoin().getOrNull<ActiveMarker>()).isEqualTo(ActiveMarker(recorded.infrastructure.toString()))
    }

    @Test
    fun `a command that needs no profile loads no module`() {
        val exits = runThroughExecutor(listOf(other, active), NeedsNoProfile())

        assertThat(exits).containsExactly(0)
        assertThat(activeLoads).isZero()
        assertThat(getKoin().getOrNull<ActiveMarker>()).isNull()
    }

    @Test
    fun `a VM target that binds teardown and status but not provisioning keeps the VM path`() {
        val vm =
            ManagedWorkspace.plugin(isVm = true) {
                fixtureLifecycleModule(null, FixtureClusterTeardown(), FixtureStatusSections(emptyList()))
            }

        assertThat(runThroughExecutor(listOf(vm), NeedsProfile())).containsExactly(0)

        assertThat(ManagedClusterCommands.bound(getKoin())).isNull()
    }

    @Test
    fun `a target that binds provisioning takes the managed path`() {
        val managed =
            ManagedWorkspace.plugin {
                fixtureLifecycleModule(
                    FixtureClusterProvisioning { ManagedWorkspace.ACCESS },
                    FixtureClusterTeardown(),
                    FixtureStatusSections(emptyList()),
                )
            }

        assertThat(runThroughExecutor(listOf(managed), NeedsProfile())).containsExactly(0)

        assertThat(ManagedClusterCommands.bound(getKoin())).isNotNull()
    }
}
