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
    /** What the lookup found for one type. */
    sealed interface Result {
        /** Exactly one flow is bound. */
        data class Found(
            val flow: ProfileSetupFlow,
        ) : Result

        /** No flow is bound, or two are; [reason] says which, naming the type. */
        data class Unavailable(
            val reason: String,
        ) : Result
    }

    /** The flow bound for [type] in [setup] or in [root], or why there is not exactly one. */
    fun find(
        type: String,
        setup: Koin,
        root: Koin,
    ): Result {
        val fromSetup = setup.getOrNull<ProfileSetupFlow>(named(type))
        val fromRoot = root.getOrNull<ProfileSetupFlow>(named(type))
        return when {
            fromSetup != null && fromRoot != null -> Result.Unavailable("Two setup flows are bound for destination '$type'.")
            fromSetup != null -> Result.Found(fromSetup)
            fromRoot != null -> Result.Found(fromRoot)
            else -> Result.Unavailable("No setup flow is bound for destination '$type'.")
        }
    }
}
