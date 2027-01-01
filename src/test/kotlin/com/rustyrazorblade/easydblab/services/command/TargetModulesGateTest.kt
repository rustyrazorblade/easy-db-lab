package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.commands.managed.ManagedWorkspace
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.services.PluginModuleLoader
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureInfrastructure
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureRegionLocation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import java.io.File

/**
 * [TargetModulesGate] loads the active target's command module; a targeted command's module is
 * built for the recorded target, and a target-less command's without reading it.
 */
class TargetModulesGateTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> = ManagedWorkspace.modules()

    @RequireProfileSetup
    private class Targeted

    @RequireProfileSetup
    @TargetLess
    private class TargetLessMarked

    private val builtFor = mutableListOf<Target?>()

    private fun gate(): TargetModulesGate {
        ManagedWorkspace.declare(
            getKoin(),
            listOf(
                ManagedWorkspace.plugin { target ->
                    builtFor += target
                    module {}
                },
            ),
        )
        return TargetModulesGate(lazy { PluginModuleLoader(get(), get(), get(), get()) }, getKoin())
    }

    /** Control: always pass `readsTarget = false`; the module is then built for no target. */
    @Test
    fun `a targeted command loads the module built for the recorded target`() {
        // The gate declares the registry first, so the state format knows the fixture target.
        val gate = gate()
        val recorded = Target(FixtureRegionLocation(ManagedWorkspace.REGION), FixtureInfrastructure("lab"))
        get<ClusterStateManager>().replace(ClusterState(name = "lab", target = recorded))

        assertThat(gate.check(callFor(Targeted::class.annotations))).isNull()

        assertThat(builtFor).containsExactly(recorded)
    }

    /** Control: always pass `readsTarget = true`; the unreadable state then fails the load. */
    @Test
    fun `a target-less command loads the module without reading the target`() {
        File(context.workingDirectory, "state.json").writeText("{")

        assertThat(gate().check(callFor(TargetLessMarked::class.annotations))).isNull()

        assertThat(builtFor).containsExactly(null)
    }

    @Test
    fun `applies is false without the annotation`() {
        val gate = TargetModulesGate(lazy { error("unused") }, getKoin())

        assertThat(gate.applies(emptyList())).isFalse()
        assertThat(gate.applies(Targeted::class.annotations)).isTrue()
    }
}
