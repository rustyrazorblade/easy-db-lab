package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import kotlinx.serialization.modules.EmptySerializersModule
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File

/**
 * Shows that [SetupApplicationContract], the setup-application case of every target's contract test,
 * fails a plugin that does not keep its word about the setup flow.
 */
class SetupApplicationContractTest {
    @TempDir
    lateinit var dir: File

    private val rootApp by lazy { koinApplication { modules(SetupBridgeDoubles.module(dir, EmptySerializersModule())) } }

    @AfterEach
    fun closeRoot() = rootApp.close()

    private val bindsFlow: () -> Module = { module { factory<ProfileSetupFlow>(named("fix")) { ProfileSetupFlow { } } } }

    private fun plugin(setup: () -> Module) = FixtureTargetPlugin("fix", EmptySerializersModule(), isVm = true, setup = setup)

    /** Control: assert only that the lookup returned a result; this plugin passes. */
    @Test
    fun `a plugin that says it binds a flow but binds none fails`() {
        assertThatThrownBy { SetupApplicationContract.check(plugin { module {} }, rootApp.koin, bindsSetupFlow = true) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("binds its flow")
    }

    @Test
    fun `a plugin that binds the flow it says it binds passes`() {
        assertThatCode { SetupApplicationContract.check(plugin(bindsFlow), rootApp.koin, bindsSetupFlow = true) }
            .doesNotThrowAnyException()
    }

    @Test
    fun `a plugin that says it binds no flow but binds one fails`() {
        assertThatThrownBy { SetupApplicationContract.check(plugin(bindsFlow), rootApp.koin, bindsSetupFlow = false) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("binds no flow")
    }

    @Test
    fun `a flow bound on the root does not pass for the setup application`() {
        val root = koinApplication { modules(SetupBridgeDoubles.module(dir, EmptySerializersModule()), bindsFlow()) }
        try {
            assertThatThrownBy { SetupApplicationContract.check(plugin { module {} }, root.koin, bindsSetupFlow = true) }
                .isInstanceOf(AssertionError::class.java)
                .hasMessageContaining("the test root binds no flow")
        } finally {
            root.close()
        }
    }
}
