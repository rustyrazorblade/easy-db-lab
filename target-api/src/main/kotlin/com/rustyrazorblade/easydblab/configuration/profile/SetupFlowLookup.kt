package com.rustyrazorblade.easydblab.configuration.profile

import org.koin.core.Koin
import org.koin.core.qualifier.named

/**
 * Finds the [ProfileSetupFlow] of one destination type.
 *
 * The flow is bound under `named(type)`, in the destination's setup application or, for the AWS
 * flow until it moves into its setup module, in the root. Exactly one of them must hold it: a flow in
 * both would make the choice silent.
 */
object SetupFlowLookup {
    /**
     * The flow bound for [type] in [setup] or in [root].
     *
     * @throws IllegalStateException naming [type] when neither holds a flow, or both do
     */
    fun find(
        type: String,
        setup: Koin,
        root: Koin,
    ): ProfileSetupFlow {
        val fromSetup = setup.getOrNull<ProfileSetupFlow>(named(type))
        val fromRoot = root.getOrNull<ProfileSetupFlow>(named(type))
        return when {
            fromSetup != null && fromRoot != null -> error("Two setup flows are bound for destination '$type'.")
            fromSetup != null -> fromSetup
            fromRoot != null -> fromRoot
            else -> error("No setup flow is bound for destination '$type'.")
        }
    }
}
