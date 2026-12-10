package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.SetupFlowLookup
import com.rustyrazorblade.easydblab.setup.setupApplication
import org.assertj.core.api.Assertions.assertThat
import org.koin.core.Koin
import org.koin.core.qualifier.named

/**
 * The setup-application case of [TargetContractTest], kept apart so a test can show that it fails
 * a plugin that breaks it.
 */
object SetupApplicationContract {
    /**
     * Builds [plugin]'s setup application on [root] and checks its flow. When [bindsSetupFlow], the
     * setup application itself holds exactly one flow under the plugin's type; otherwise it holds none.
     * [root] must bind no flow, so a flow found through the root cannot pass.
     */
    fun check(
        plugin: TargetPlugin,
        root: Koin,
        bindsSetupFlow: Boolean,
    ) {
        assertThat(root.getOrNull<ProfileSetupFlow>(named(plugin.type))).describedAs("the test root binds no flow").isNull()
        val setup = setupApplication(plugin, root)
        try {
            val own = setup.koin.getOrNull<ProfileSetupFlow>(named(plugin.type))
            if (bindsSetupFlow) {
                assertThat(own).describedAs("the ${plugin.type} setup application binds its flow").isNotNull()
                assertThat(SetupFlowLookup.find(plugin.type, setup.koin, root)).isInstanceOf(SetupFlowLookup.Result.Found::class.java)
            } else {
                assertThat(own).describedAs("the ${plugin.type} setup application binds no flow").isNull()
            }
        } finally {
            setup.close()
        }
    }
}
