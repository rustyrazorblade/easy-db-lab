package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.services.PluginModuleLoader
import org.koin.core.Koin

/**
 * Loads the active target's command module (a managed target's lifecycle ports) into [koin] for a
 * [RequireProfileSetup] command. It never refuses. It runs after [ProfileSetupGate], so the module is
 * loaded only once the profile is known to be set up; a command that needs no profile loads nothing.
 *
 * @param loader built on first use, so the target registry stays off the startup path
 */
class TargetModulesGate(
    private val loader: Lazy<PluginModuleLoader>,
    private val koin: Koin,
) : CommandGate {
    override fun applies(annotations: List<Annotation>): Boolean = annotations.any { it is RequireProfileSetup }

    override fun check(call: GateCall): Int? {
        loader.value.load(koin, readsTarget = !call.annotations.isTargetLess())
        return null
    }
}
