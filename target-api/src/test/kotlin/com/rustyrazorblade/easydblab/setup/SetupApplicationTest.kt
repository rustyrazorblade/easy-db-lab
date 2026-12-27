package com.rustyrazorblade.easydblab.setup

import com.rustyrazorblade.easydblab.configuration.FixtureTargetPlugin
import com.rustyrazorblade.easydblab.configuration.profile.DestinationSetup
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.configuration.profile.SetupFlowLookup
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.output.Prompter
import kotlinx.serialization.modules.EmptySerializersModule
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.Koin
import org.koin.core.error.DefinitionOverrideException
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.koin.dsl.onClose
import java.io.File

/**
 * The setup application that [setupApplication] builds over a root of [SetupBridgeDoubles], and the
 * flow lookup across it and the root.
 */
class SetupApplicationTest {
    @TempDir
    lateinit var dir: File

    private val rootApp by lazy { koinApplication { modules(SetupBridgeDoubles.module(dir, EmptySerializersModule())) } }
    private val root: Koin get() = rootApp.koin

    @AfterEach
    fun closeRoot() = rootApp.close()

    /** A setup-module object that uses a bridged type and records its close. */
    class Uses(
        val bus: EventBus,
    ) {
        var closed = false
    }

    /** A listener on the root's bus that records whether the bus closed it. */
    private class ClosingListener : EventListener {
        var closed = false

        override fun onEvent(envelope: EventEnvelope) = Unit

        override fun close() {
            closed = true
        }
    }

    private fun plugin(setup: () -> Module) = FixtureTargetPlugin("fix", EmptySerializersModule(), isVm = true, setup = setup)

    @Test
    fun `every bridged type resolves to the root's own object`() {
        val app = setupApplication(plugin { module {} }, root)

        SetupBridge.IMPORTS.forEach { import ->
            assertThat(app.koin.get<Any>(import.type)).isSameAs(root.get<Any>(import.type))
        }
        app.close()
    }

    /** Control: close the root's objects with the setup application; the root's bus is closed too. */
    @Test
    fun `a setup module's object uses the root's bus and closing the application closes only its own objects`() {
        val rootListener = ClosingListener()
        root.get<EventBus>().addListener(rootListener)
        val app = setupApplication(plugin { module { single { Uses(get()) } onClose { it?.closed = true } } }, root)
        val uses = app.koin.get<Uses>()

        app.close()

        assertThat(uses.bus).isSameAs(root.get<EventBus>())
        assertThat(uses.closed).isTrue()
        assertThat(rootListener.closed).isFalse()
        assertThat(root.getOrNull<Uses>()).isNull()
        assertThat(root.get<Prompter>()).isNotNull()
    }

    /** Control: build with overrides on; the module's prompter replaces the bridged one and no error is thrown. */
    @Test
    fun `a setup module that binds a bridged type fails, naming it, and leaves the root as it was`() {
        val before = root.get<Prompter>()
        val conflicting = plugin { module { single<Prompter> { error("never built") } } }

        assertThatThrownBy { setupApplication(conflicting, root) }
            .isInstanceOf(DefinitionOverrideException::class.java)
            .hasMessageContaining(Prompter::class.qualifiedName)

        assertThat(root.get<Prompter>()).isSameAs(before)
    }

    private fun flow(
        name: String,
        into: MutableList<String>,
    ): Module = module { factory<ProfileSetupFlow>(named("fix")) { ProfileSetupFlow { into += name } } }

    @Test
    fun `the lookup finds the flow in the setup application or in the root`() {
        val ran = mutableListOf<String>()
        val fromSetup = setupApplication(plugin { flow("setup", ran) }, root)
        found(SetupFlowLookup.find("fix", fromSetup.koin, root)).run(DestinationSetup("", null))
        fromSetup.close()

        root.loadModules(listOf(flow("root", ran)))
        val empty = setupApplication(plugin { module {} }, root)
        found(SetupFlowLookup.find("fix", empty.koin, root)).run(DestinationSetup("", null))
        empty.close()

        assertThat(ran).containsExactly("setup", "root")
    }

    private fun found(result: SetupFlowLookup.Result): ProfileSetupFlow =
        when (result) {
            is SetupFlowLookup.Result.Found -> result.flow
            is SetupFlowLookup.Result.Unavailable -> throw AssertionError(result.reason)
        }

    /** Control: return the setup application's flow first; the lookup finds a flow. */
    @Test
    fun `a flow in both fails and a flow in neither fails, each naming the type`() {
        val ran = mutableListOf<String>()
        val none = setupApplication(plugin { module {} }, root)
        assertThat(SetupFlowLookup.find("fix", none.koin, root))
            .isEqualTo(SetupFlowLookup.Result.Unavailable("No setup flow is bound for destination 'fix'."))
        none.close()

        root.loadModules(listOf(flow("root", ran)))
        val both = setupApplication(plugin { flow("setup", ran) }, root)
        assertThat(SetupFlowLookup.find("fix", both.koin, root))
            .isEqualTo(SetupFlowLookup.Result.Unavailable("Two setup flows are bound for destination 'fix'."))
        both.close()
        assertThat(ran).isEmpty()
    }
}
