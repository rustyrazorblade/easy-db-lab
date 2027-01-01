package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.SharedK3s
import com.rustyrazorblade.easydblab.commands.managed.ManagedNodeList
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.kubernetes.ProxiedKubernetesClientFactory
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterAccess
import io.fabric8.kubernetes.api.model.ServiceAccountBuilder
import io.fabric8.kubernetes.api.model.authentication.TokenRequestBuilder
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBindingBuilder
import io.fabric8.kubernetes.client.Config
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * The managed `up`'s kubeconfig bootstrap against a real API server (the shared K3s): with a
 * provider-style bootstrap token, it makes the admin service account and its token Secret, writes a
 * 0600 kubeconfig that authenticates as that account, and returns once the nodes are `Ready`. The
 * written kubeconfig is then what `status` lists the nodes with.
 *
 * The bootstrap token is a service-account token of a `cluster-admin` account in a namespace of this
 * test's own, as a provider's short-lived admin token is.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ServiceAccountKubeconfigIntegrationTest {
    @TempDir
    lateinit var workspace: File

    private lateinit var endpoint: String
    private lateinit var caData: String
    private lateinit var bootstrapToken: String

    /** Short waits: the shared cluster is already up and its token controller fills a Secret in seconds. */
    private val timing =
        ServiceAccountKubeconfig.Timing(
            bootstrap = Duration.ofSeconds(30),
            token = Duration.ofSeconds(30),
            nodesReady = Duration.ofSeconds(60),
            interval = Duration.ofMillis(250),
        )

    @BeforeAll
    fun createBootstrapIdentity() {
        SharedK3s.createNamespace(NAMESPACE)
        val config = Config.fromKubeconfig(SharedK3s.kubeConfigYaml())
        endpoint = config.masterUrl
        caData = config.caCertData
        SharedK3s.client().use { client ->
            client
                .serviceAccounts()
                .inNamespace(NAMESPACE)
                .resource(
                    ServiceAccountBuilder()
                        .withNewMetadata()
                        .withName(BOOTSTRAP)
                        .endMetadata()
                        .build(),
                ).create()
            client
                .rbac()
                .clusterRoleBindings()
                .resource(
                    ClusterRoleBindingBuilder()
                        .withNewMetadata()
                        .withName("$NAMESPACE-$BOOTSTRAP")
                        .endMetadata()
                        .withNewRoleRef()
                        .withApiGroup("rbac.authorization.k8s.io")
                        .withKind("ClusterRole")
                        .withName("cluster-admin")
                        .endRoleRef()
                        .addNewSubject()
                        .withKind("ServiceAccount")
                        .withName(BOOTSTRAP)
                        .withNamespace(NAMESPACE)
                        .endSubject()
                        .build(),
                ).create()
            bootstrapToken =
                client
                    .serviceAccounts()
                    .inNamespace(NAMESPACE)
                    .withName(BOOTSTRAP)
                    .tokenRequest(
                        TokenRequestBuilder()
                            .withNewSpec()
                            .withExpirationSeconds(TOKEN_SECONDS)
                            .endSpec()
                            .build(),
                    ).status
                    .token
        }
    }

    private fun mint(calls: AtomicInteger): MintedKubeconfig =
        ServiceAccountKubeconfig(workspace, ProxiedKubernetesClientFactory(), timing).mint(
            ClusterAccess(
                endpoint,
                caData,
                { bootstrapToken.also { calls.incrementAndGet() } },
                nodeCount = 1,
                allowedCidrs = listOf("0.0.0.0/0"),
            ),
        )

    @Test
    fun `the bootstrap writes an owner-only kubeconfig that lists the Ready nodes, asking for the token on each request`() {
        val calls = AtomicInteger()

        val minted = mint(calls)
        val written = minted.file

        assertThat(written).isEqualTo(WorkspaceKubeconfig.file(workspace))
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(written.toPath()))).isEqualTo("rw-------")
        assertThat(written.readText()).doesNotContain(bootstrapToken)
        val nodes = ProxiedKubernetesClientFactory().createClient(written.toPath()).use { it.nodes().list().items }
        assertThat(nodes).isNotEmpty
        assertThat(minted.readyNodes).isEqualTo(nodes.size)
        assertThat(calls.get()).isGreaterThan(1)
    }

    @Test
    fun `a second bootstrap reuses the token Secret`() {
        mint(AtomicInteger())
        val firstUid = adminSecretUid()

        mint(AtomicInteger())

        assertThat(adminSecretUid()).isEqualTo(firstUid)
    }

    @Test
    fun `status lists each node of the written kubeconfig and counts the Ready ones out of the recorded count`() {
        val written = mint(AtomicInteger()).file
        val node =
            SharedK3s.client().use {
                it
                    .nodes()
                    .list()
                    .items
                    .first()
            }

        val block = ManagedNodeList.render(workspace, recorded = 2) { ProxiedKubernetesClientFactory().createClient(written.toPath()) }

        val row = block.lines().single { node.metadata.name in it }
        assertThat(row.split(Regex("\\s+")).filter { it.isNotEmpty() })
            .startsWith(node.metadata.name, "True", node.metadata.labels.getValue(Constants.Kubernetes.INSTANCE_TYPE_LABEL))
        assertThat(block).contains("=== NODES ===", "INSTANCE TYPE", "ZONE")
        assertThat(block.lines().last()).isEqualTo("  Ready: 1 of 2 nodes")
    }

    private fun adminSecretUid(): String =
        SharedK3s.client().use { client ->
            client
                .secrets()
                .inNamespace(Constants.Kubernetes.ADMIN_NAMESPACE)
                .withName(Constants.Kubernetes.ADMIN_TOKEN_SECRET)
                .get()
                .metadata
                .uid
        }

    private companion object {
        const val NAMESPACE = "managed-bootstrap"
        const val BOOTSTRAP = "provider-admin"
        const val TOKEN_SECONDS = 3600L
    }
}
