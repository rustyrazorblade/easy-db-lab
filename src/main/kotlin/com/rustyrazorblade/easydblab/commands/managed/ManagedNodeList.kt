package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.reason
import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import io.fabric8.kubernetes.api.model.Node
import io.fabric8.kubernetes.client.KubernetesClient
import java.io.File

/**
 * The `=== NODES ===` block of a managed cluster's `status`: each node's name, whether it is
 * `Ready`, its instance type and its zone, then how many nodes are `Ready` out of the node count
 * the workspace recorded, read with the workspace kubeconfig `up` wrote. The count is here and not
 * in the target's section: the provider reports a node group's desired size, and only the
 * cluster's API knows how many nodes are ready. Counting out of the recorded count, not the
 * listed nodes, shows a node that never joined.
 */
object ManagedNodeList {
    /** The text printed when `up` has not written the kubeconfig. */
    const val NO_KUBECONFIG = "no kubeconfig yet: run 'up' to create the cluster."

    /** The start of the line printed when the nodes cannot be listed. */
    const val UNAVAILABLE = "the nodes cannot be listed"

    private val HEADER = listOf("NAME", "READY", "INSTANCE TYPE", "ZONE")

    /**
     * The block for the cluster of [workspace], whose `init` recorded [recorded] nodes, read with a
     * client [openClient] opens only when the kubeconfig exists. A node list that cannot be read
     * (a kubeconfig that cannot be parsed, or a cluster API that does not answer, such as one a
     * partial `down` deleted) is one line with the reason, so `status` still prints and exits 0.
     */
    fun render(
        workspace: File,
        recorded: Int?,
        openClient: () -> KubernetesClient,
    ): String {
        val body =
            when {
                !WorkspaceKubeconfig.exists(workspace) -> listOf(NO_KUBECONFIG)
                else ->
                    runCatchingException { openClient().use { client -> nodes(client.nodes().list().items, recorded) } }
                        .getOrElse { e -> listOf("$UNAVAILABLE: ${e.reason()}") }
            }
        return (listOf("", "=== NODES ===") + body).joinToString("\n")
    }

    /**
     * The table of [nodes], then the line that counts the `Ready` ones out of [recorded], or out of
     * the listed nodes when the workspace recorded no count.
     */
    fun nodes(
        nodes: List<Node>,
        recorded: Int?,
    ): List<String> = table(nodes) + "  Ready: ${nodes.count(::isReady)} of ${recorded ?: nodes.size} nodes"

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
