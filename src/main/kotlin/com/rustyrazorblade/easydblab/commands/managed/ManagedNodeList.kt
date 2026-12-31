package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import io.fabric8.kubernetes.api.model.Node
import io.fabric8.kubernetes.client.KubernetesClient
import java.io.File

/**
 * The `=== NODES ===` block of a managed cluster's `status`: each node's name, whether it is
 * `Ready`, its instance type and its zone, read with the workspace kubeconfig `up` wrote.
 */
object ManagedNodeList {
    /** The text printed when `up` has not written the kubeconfig. */
    const val NO_KUBECONFIG = "no kubeconfig yet: run 'up' to create the cluster."

    private const val ROW = "  %-40s %-8s %-16s %s"

    /** The block for the cluster of [workspace], read with a client [openClient] opens only when the kubeconfig exists. */
    fun render(
        workspace: File,
        openClient: () -> KubernetesClient,
    ): String {
        val body =
            when {
                !WorkspaceKubeconfig.exists(workspace) -> listOf(NO_KUBECONFIG)
                else ->
                    openClient().use { client ->
                        listOf(ROW.format("NAME", "READY", "INSTANCE TYPE", "ZONE")) +
                            client
                                .nodes()
                                .list()
                                .items
                                .map(::row)
                    }
            }
        return (listOf("", "=== NODES ===") + body).joinToString("\n")
    }

    private fun row(node: Node): String {
        val labels = node.metadata?.labels.orEmpty()
        val ready =
            node.status
                ?.conditions
                .orEmpty()
                .any { it.type == "Ready" && it.status == "True" }
        return ROW.format(
            node.metadata?.name.orEmpty(),
            if (ready) "True" else "False",
            labels[Constants.Kubernetes.INSTANCE_TYPE_LABEL].orEmpty(),
            labels[Constants.Kubernetes.ZONE_LABEL].orEmpty(),
        )
    }
}
