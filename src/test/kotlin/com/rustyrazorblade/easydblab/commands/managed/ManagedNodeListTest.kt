package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.kubernetes.ProxiedKubernetesClientFactory
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import io.fabric8.kubernetes.api.model.Node
import io.fabric8.kubernetes.api.model.NodeBuilder
import io.fabric8.kubernetes.client.KubernetesClientException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.net.ConnectException

/**
 * The node block of a managed cluster's `status`. Its table lines up for any node names: every
 * column of every row starts where its header starts, whatever the length of the names, the
 * instance types and the zones. EKS names its nodes `ip-10-91-17-213.us-west-2.compute.internal`
 * (42 characters). Its last line counts the `Ready` nodes out of the node count the workspace
 * recorded, so a node that never joined shows. A node list that cannot be read, from a
 * cluster API that does not answer or a kubeconfig that cannot be parsed, is one line with the reason.
 */
class ManagedNodeListTest {
    @TempDir
    lateinit var workspace: File

    /** One table case: the nodes' names, instance types and zones. */
    data class Case(
        val label: String,
        val nodes: List<Triple<String, String, String>>,
    ) {
        override fun toString(): String = label
    }

    companion object {
        private const val LONGEST_NODE_NAME = 253

        @JvmStatic
        fun cases(): List<Case> =
            listOf(
                Case("short names", listOf(Triple("db0", "m5.xlarge", "us-west-2a"), Triple("db1", "m5.xlarge", "us-west-2b"))),
                Case(
                    "EKS names",
                    listOf(
                        Triple("ip-10-91-17-213.us-west-2.compute.internal", "i7i.xlarge", "us-west-2a"),
                        Triple("ip-10-91-6-7.us-west-2.compute.internal", "i7i.xlarge", "us-west-2b"),
                    ),
                ),
                Case("the longest node name", listOf(Triple("n".repeat(LONGEST_NODE_NAME), "m5.xlarge", "a"))),
                Case("a long instance type", listOf(Triple("db0", "m7gd.metal-48xlarge.long", "eu-central-2-zone-x"))),
            )

        /** The nodes of [case], every other one `Ready`, the first included. */
        private fun nodesOf(case: Case): List<Node> =
            case.nodes.mapIndexed { i, (name, type, zone) -> node(name, type, zone, ready = i % 2 == 0) }

        private fun node(
            name: String,
            instanceType: String,
            zone: String,
            ready: Boolean,
        ): Node =
            NodeBuilder()
                .withNewMetadata()
                .withName(name)
                .addToLabels(Constants.Kubernetes.INSTANCE_TYPE_LABEL, instanceType)
                .addToLabels(Constants.Kubernetes.ZONE_LABEL, zone)
                .endMetadata()
                .withNewStatus()
                .addNewCondition()
                .withType("Ready")
                .withStatus(if (ready) "True" else "False")
                .endCondition()
                .endStatus()
                .build()
    }

    @ParameterizedTest
    @MethodSource("cases")
    fun `every column starts where its header starts`(case: Case) {
        val nodes = nodesOf(case)

        val table = ManagedNodeList.table(nodes)

        val header = table.first()
        val starts = listOf("READY", "INSTANCE TYPE", "ZONE").map(header::indexOf)
        case.nodes.zip(table.drop(1)).forEachIndexed { i, (cells, row) ->
            val (name, type, zone) = cells
            assertThat(row.trimStart()).startsWith("$name ")
            assertThat(row.substring(starts[0])).startsWith(if (i % 2 == 0) "True " else "False ")
            assertThat(row.substring(starts[1])).startsWith("$type ")
            assertThat(row.substring(starts[2])).isEqualTo(zone)
        }
    }

    @ParameterizedTest
    @MethodSource("cases")
    fun `the last line counts the ready nodes out of the recorded node count`(case: Case) {
        val nodes = nodesOf(case)
        val recorded = case.nodes.size + 1

        val block = ManagedNodeList.nodes(nodes, recorded)

        val ready = (case.nodes.size + 1) / 2
        assertThat(block.last()).isEqualTo("  Ready: $ready of $recorded nodes")
        assertThat(block.dropLast(1)).isEqualTo(ManagedNodeList.table(nodes))
    }

    @ParameterizedTest
    @MethodSource("cases")
    fun `with no recorded node count the last line counts out of the listed nodes`(case: Case) {
        val block = ManagedNodeList.nodes(nodesOf(case), recorded = null)

        assertThat(block.last()).isEqualTo("  Ready: ${(case.nodes.size + 1) / 2} of ${case.nodes.size} nodes")
    }

    @Test
    fun `a kubeconfig that cannot be parsed is one line with the reason`() {
        val file = WorkspaceKubeconfig.file(workspace).apply { writeText("{ not: [a kubeconfig") }

        val block = ManagedNodeList.render(workspace, recorded = 1) { ProxiedKubernetesClientFactory().createClient(file.toPath()) }

        assertThat(block.lines().last()).startsWith("${ManagedNodeList.UNAVAILABLE}: ").contains("could not be parsed")
    }

    @Test
    fun `a cluster API that does not answer is one line with the reason`() {
        WorkspaceKubeconfig.file(workspace).writeText("apiVersion: v1\n")

        val block =
            ManagedNodeList.render(workspace, recorded = 1) {
                throw KubernetesClientException("An error has occurred.", ConnectException("Connection refused"))
            }

        assertThat(block.lines().last()).isEqualTo("${ManagedNodeList.UNAVAILABLE}: Connection refused")
    }
}
