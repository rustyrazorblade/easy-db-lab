package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.KitStoreVariables
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import java.io.File

/**
 * Prepares the environment of every process a kit runs on the operator's machine: `type: shell`
 * steps in `install:` and in phases, phase scripts, and hook scripts.
 *
 * Every one of them gets the same two things, so a kit reaches the cluster the same way wherever its
 * code runs:
 * - `<workspace>/bin` first on `PATH`, with the tool wrappers written there before the process
 *   starts, so `kubectl`, `helm`, `curl` and the other wrapped tools go through the SOCKS tunnel
 *   (or straight to the nodes in the tailscale and direct network modes), indirect calls included;
 * - `KUBECONFIG` set to the absolute path of the workspace kubeconfig, used as it is. Kit scripts
 *   read this value (`export KUBECONFIG="${KUBECONFIG:?...}"`) rather than a path rendered into
 *   them, so a moved or renamed workspace still reaches its own cluster;
 * - `EDL_KIT_LIB` set to the absolute path of the shared kit shell library in `<workspace>/bin`,
 *   which kit scripts source;
 * - the kit storage contract, the `STORE_*` variables ([KitStoreVariables]) that [kitStore] gives
 *   the kit, so a script reaches the kit's objects without naming a cloud.
 *
 * @param installer writes the wrappers into the workspace
 * @param kitStore the provider's adapter of the kit storage contract
 */
class KitProcessEnvironment(
    private val installer: ToolWrapperInstaller,
    private val kitStore: KitStore,
) {
    /**
     * Applies the kit process environment of the kit [kitName] of [state]'s cluster to [builder]
     * for [workspace], on top of [variables].
     *
     * @return [builder], for chaining
     * @throws IllegalStateException if the workspace kubeconfig does not exist, before anything is written
     */
    fun applyTo(
        builder: ProcessBuilder,
        workspace: File,
        variables: Map<String, String>,
        state: ClusterState,
        kitName: String,
    ): ProcessBuilder {
        val kubeconfig = WorkspaceKubeconfig.require(workspace)
        installer.install(workspace)
        val environment = builder.environment()
        val inheritedPath = environment["PATH"]
        environment.putAll(variables)
        environment.putAll(kitStore.variables(state, kitName).toMap())
        environment["KUBECONFIG"] = kubeconfig.path
        val bin = File(workspace, Constants.ToolWrappers.DIRECTORY).absoluteFile
        environment[Constants.Kit.LIBRARY_ENV] = File(bin, Constants.ToolWrappers.KIT_LIBRARY).path
        environment["PATH"] = listOfNotNull(bin.path, inheritedPath).joinToString(File.pathSeparator)
        return builder
    }
}
