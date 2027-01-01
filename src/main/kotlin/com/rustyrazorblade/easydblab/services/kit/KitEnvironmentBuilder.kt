package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.kitTemplateVariables
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitRefVars
import com.rustyrazorblade.easydblab.services.UnservedEndpoints

/**
 * Builds the environment a kit phase runs with: the kit's arg defaults, the values `kit install`
 * resolved, the runtime args, the cluster state variables, `BACKUP_NAME` and the kit-ref target
 * variables.
 */
class KitEnvironmentBuilder(
    private val kitStore: KitStore,
    private val kitRefVars: KitRefVars,
) {
    /**
     * The environment for [request]'s phase. Throws `TargetEndpointNotServedException` when a
     * kit-ref target endpoint no pod serves is needed, and `ConfigurationException` when a kit-ref
     * target's `kit.yaml` cannot be read.
     */
    fun build(
        request: KitPhaseRequest,
        config: KitConfig?,
    ): Map<String, String> {
        val argDefaults = config?.args?.associate { it.variable to it.default }.orEmpty()
        // Read installed arg values written by kit install, overriding the kit defaults.
        // This ensures phases like platform-pvs use the actual installed STORAGE_SIZE
        // (e.g. 100Gi) rather than the kit default (e.g. 10Ti), keeping PV capacity
        // consistent with the PVC request in the rendered manifest.
        val resolvedArgs = request.kit.resolvedArgs()
        val storageSize = resolvedArgs["STORAGE_SIZE"] ?: argDefaults["STORAGE_SIZE"] ?: ""
        val base =
            kitTemplateVariables(
                state = request.state,
                workspace = request.workspace,
                kitName = request.kit.name,
                storageSize = storageSize,
                kitStore = kitStore,
            ).toMap()
        // base carries the absolute workspace KUBECONFIG, which typed steps interpolate;
        // KitProcessEnvironment sets the same path again for every process it launches.
        // Apply in order: argDefaults → resolvedArgs → cluster state (base) → BACKUP_NAME.
        // argDefaults first so cluster-state values in base take precedence over kit defaults;
        // resolvedArgs overlays defaults with user-specified install-time values.
        val env = argDefaults + resolvedArgs + request.runtimeArgs + base
        val kitRefEnv =
            config
                ?.let { kitRefVars.resolve(it, resolvedArgs, request.state, unservedEndpoints(request.requestedPhase)) }
                .orEmpty()
        return env + ("BACKUP_NAME" to request.backupName) + kitRefEnv
    }

    /**
     * A teardown phase removes what this kit made, and its target is usually stopped first, so it
     * runs without the vars of a target endpoint no pod serves; every other phase fails.
     */
    private fun unservedEndpoints(phase: String): UnservedEndpoints =
        when (phase) {
            Constants.Kit.PHASE_STOP, Constants.Kit.PHASE_UNINSTALL -> UnservedEndpoints.OMIT
            else -> UnservedEndpoints.FAIL
        }
}
