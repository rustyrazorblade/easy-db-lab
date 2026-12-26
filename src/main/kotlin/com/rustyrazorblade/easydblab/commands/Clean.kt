package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.deleteWithoutFollowingLinks
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.proxy.EnvScriptWriter
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import picocli.CommandLine.Command

/**
 * Cleans up generated files from the workspace.
 *
 * It removes only what easy-db-lab wrote. With a `state.json` that is the workspace's generated
 * files and directories, the tool wrappers and an empty `artifacts/`. With none it is only
 * [ownFiles], the files easy-db-lab writes into any directory, and the tool wrappers: a directory
 * that holds no cluster may hold the user's own files under the same names. In `bin/` it removes the
 * wrappers and their marker, by name; any other file there stays, and so does `bin/` itself while
 * it holds one.
 *
 * Removing `state.local.json` unbinds the directory. `init --clean` keeps it ([keepBinding]): `init`
 * has just bound the directory, and a workspace's profile never changes.
 *
 * @param keepBinding keeps `state.local.json`
 */
@TargetLess
@Command(
    name = "clean",
    description = ["Clean up generated files from the workspace"],
)
class Clean(
    private val keepBinding: Boolean = false,
) : PicoCommand,
    KoinComponent {
    private val context: Context by inject()
    private val eventBus: EventBus by inject()
    private val toolWrapperInstaller: ToolWrapperInstaller by inject()
    private val clusterStateManager: ClusterStateManager by inject()

    companion object {
        /** The files easy-db-lab writes into a directory with or without a cluster: the binding, the locks, the proxy files. */
        val ownFiles =
            listOf(
                Constants.Workspace.LOCAL_STATE_FILE,
                Constants.ClusterStateFile.LOCK_FILE,
                Constants.Vpc.SOCKS5_PROXY_STATE_FILE,
                Constants.Proxy.ENV_FILE,
                Constants.Proxy.ENV_LOCK_FILE,
                Constants.Proxy.TUNNEL_LOCK_FILE,
            )

        val filesToClean =
            listOf(
                Constants.ConfigPaths.CASSANDRA_PATCH_FILE,
                Constants.Workspace.SSH_CONFIG_FILE,
                EnvScriptWriter.FILE_NAME,
                Constants.Workspace.STRESS_ENV_FILE,
                Constants.Workspace.SETUP_INSTANCE_SCRIPT,
                CLUSTER_STATE,
                Constants.Workspace.AXONOPS_CONFIG_FILE,
                Constants.K3s.LOCAL_KUBECONFIG,
            ) + ownFiles

        val directoriesToClean =
            listOf(
                "provisioning",
                "cassandra",
                "k8s",
            )
    }

    override fun execute() {
        val holdsCluster = clusterStateManager.exists()
        val files = if (holdsCluster) filesToClean else ownFiles
        for (f in files.filterNot { keepBinding && it == Constants.Workspace.LOCAL_STATE_FILE }) {
            context.workspaceFile(f).deleteWithoutFollowingLinks()
        }
        toolWrapperInstaller.remove(context.workingDirectory)
        if (holdsCluster) cleanClusterDirectories()
    }

    private fun cleanClusterDirectories() {
        for (d in directoriesToClean) {
            context.workspaceFile(d).deleteWithoutFollowingLinks()
        }
        val artifacts = context.workspaceFile("artifacts")

        if (artifacts.isDirectory) {
            if (artifacts.listFiles().isEmpty()) {
                artifacts.delete()
            } else {
                eventBus.emit(Event.Command.ArtifactsNotEmpty)
            }
        }
    }
}
