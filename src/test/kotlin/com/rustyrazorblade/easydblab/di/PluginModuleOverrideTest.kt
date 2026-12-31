package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.FixtureTargetPlugin
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.fixtureEventSerializers
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.services.PluginModuleLoader
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureManagedDestination
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureRegionLocation
import com.rustyrazorblade.easydblab.services.lifecycle.fixtureLifecycleSerializers
import kotlinx.serialization.modules.plus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File

/**
 * Every target module the CLI ships loads over the core's full module list with overrides off: no
 * target rebinds a type the core provides. The targets come from the registry (`META-INF/services`),
 * not from naming their classes, so a new target is checked when it is added. A target that does
 * rebind one fails the command with `Command.PluginModuleConflict`.
 */
class PluginModuleOverrideTest {
    @TempDir
    lateinit var tempDir: File

    private val workspace: File get() = File(tempDir, "workspace").apply { mkdirs() }

    private fun production(): KoinApplication {
        val ready = StartupProfile.Ready(workspace, File(tempDir, "home"), ProcessEnvironment(emptyMap()), ActiveProfile.BUILT_IN)
        return koinApplication { modules(KoinModules.getAllModules(ready)) }
    }

    @Test
    fun `every registered target's module loads over the core modules with overrides off`() {
        val registry = TargetPlugins.load()
        assertThat(registry.types).contains("aws", "aws-eks")

        registry.types.forEach { type ->
            val app = production()
            try {
                File(workspace, CLUSTER_STATE).writeText(
                    """{ "name": "lab", "target": { "location": { "type": "$type", "region": "us-west-2" } } }""",
                )
                val target =
                    app.koin
                        .get<ClusterStateManager>()
                        .load()
                        .target
                assertThat(target?.location?.region).isEqualTo("us-west-2")

                app.koin.loadModules(listOf(registry.forType(type).module(target)), allowOverride = false)
            } finally {
                app.close()
            }
        }
    }

    @Test
    fun `a target module that binds a type the core provides fails with the conflict`() {
        val rebinding =
            FixtureTargetPlugin(
                FixtureManagedDestination.TYPE,
                fixtureEventSerializers + fixtureLifecycleSerializers,
                displayName = "Rebinding fixture",
                isVm = false,
                commands = { module { single<VpcService> { error("never resolved") } } },
            )
        val registry = TargetPlugins(listOf(rebinding))
        val store = ProfileStore(File(tempDir, "profile"), registry.serializers, SetupBridgeDoubles.NoEarlierProfile)
        store.replace(Profile(email = "user@example.com", destination = FixtureManagedDestination(FixtureRegionLocation("us-west-2"))))
        val app = production()
        try {
            val koin = app.koin
            val loader = PluginModuleLoader(registry, store, koin.get(), koin.get<EventBus>())

            assertThatThrownBy { loader.load(koin, readsTarget = false) }
                .isInstanceOf(CommandFailedException::class.java)
                .hasMessageContaining("The Rebinding fixture command module binds a type the core already provides")
                .hasMessageContaining("VpcService")
        } finally {
            app.close()
        }
    }
}
