package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.reason
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import io.fabric8.kubernetes.api.model.Node
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientException
import java.io.File

/**
 * The `=== NODES ===` block of a managed cluster's `status`: each node's name, whether it is
 * `Ready`, its instance type and its zone, then how many of the nodes are `Ready`, read with the
 * workspace kubeconfig `up` wrote. The provider reports a node group's desired size; only the
 * cluster's API knows how many nodes are ready.
 */
object ManagedNodeList {
    /** The text printed when `up` has not written the kubeconfig. */
    const val NO_KUBECONFIG = "no kubeconfig yet: run 'up' to create the cluster."

    /** The start of the line printed when the cluster API does not answer. */
    const val UNREACHABLE = "the cluster API cannot be reached"

    private val HEADER = listOf("NAME", "READY", "INSTANCE TYPE", "ZONE")

    /**
     * The block for the cluster of [workspace], read with a client [openClient] opens only when the
     * kubeconfig exists. A cluster API that does not answer, such as one a partial `down` deleted,
     * reads as one line with the reason, so `status` still prints and exits 0.
     */
    fun render(
        workspace: File,
        openClient: () -> KubernetesClient,
    ): String {
        val body =
            when {
                !WorkspaceKubeconfig.exists(workspace) -> listOf(NO_KUBECONFIG)
                else ->
                    try {
                        openClient().use { client -> nodes(client.nodes().list().items) }
                    } catch (e: KubernetesClientException) {
                        listOf("$UNREACHABLE: ${e.reason()}")
                    }
            }
        return (listOf("", "=== NODES ===") + body).joinToString("\n")
    }

    /** The table of [nodes], then the line that counts the `Ready` ones. */
    fun nodes(nodes: List<Node>): List<String> = table(nodes) + "  Ready: ${nodes.count(::isReady)} of ${nodes.size} nodes"

    /** The header and one row for each of [nodes], each column as wide as its widest cell. */
    fun table(nodes: List<Node>): List<String> {
        val rows = listOf(HEADER) + nodes.map(::cells)
        val widths = HEADER.indices.map { column -> rows.maxOf { it[column].length } }
        return rows.map { cells ->
            cells
                .mapIndexed { column, cell -> if (column == cells.lastIndex) cell else cell.padEnd(widths[column]) }
                .joinToString(separator = " ", prefix = "  ")
        }
    }

    private fun isReady(node: Node): Boolean =
        node.status
            ?.conditions
            .orEmpty()
            .any { it.type == "Ready" && it.status == "True" }

    private fun cells(node: Node): List<String> {
        val labels = node.metadata?.labels.orEmpty()
        return listOf(
            node.metadata?.name.orEmpty(),
            if (isReady(node)) "True" else "False",
            labels[Constants.Kubernetes.INSTANCE_TYPE_LABEL].orEmpty(),
            labels[Constants.Kubernetes.ZONE_LABEL].orEmpty(),
        )
    }
}
