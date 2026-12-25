package com.rustyrazorblade.easydblab.configuration.pyroscope

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.SharedK3s
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.api.model.ServiceAccountBuilder
import io.fabric8.kubernetes.api.model.authentication.TokenRequestBuilder
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBindingBuilder
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.util.Base64
import java.util.UUID

/**
 * Runs the `config.alloy` and `process-names.alloy` that [PyroscopeManifestBuilder] renders into the
 * agent ConfigMap, mounted where the DaemonSet mounts them, in the Alloy release the agent runs,
 * against the shared K3s cluster.
 *
 * Alloy runs as a plain container, not a pod, so the test gives it what a pod would have: the
 * in-cluster env (`KUBERNETES_SERVICE_HOST`/`PORT`), a service account token and the cluster CA at
 * the standard path, the RBAC the builder renders, and `HOSTNAME` set to the K3s node's name. It
 * runs privileged in the host PID namespace, as the DaemonSet does (`privileged`, `hostPID`):
 * `pyroscope.ebpf` is unhealthy without both. The API server is reached as `kubernetes.default.svc`,
 * a name in its serving certificate, mapped to the node's address.
 */
class AlloyConfigIntegrationTest : BaseKoinTest() {
    private companion object {
        const val API_PORT = 12345
        const val API_SERVER_NAME = "kubernetes.default.svc"
        const val API_SERVER_PORT = "6443"
        const val SERVICE_ACCOUNT_DIR = "/var/run/secrets/kubernetes.io/serviceaccount"
        const val SERVICE_ACCOUNT = "alloy"
        const val PROFILE_SERVICE = "x"
        const val POD_LABEL = "__meta_kubernetes_pod_label_easydblab_profile_service"
        const val MODULE_INSTANCE = "process_names.edl_process_names.all"
        const val TOKEN_SECONDS = 3600L
        val WAIT: Duration = Duration.ofSeconds(90)
        val POLL: Duration = Duration.ofSeconds(1)
    }

    private val suffix = UUID.randomUUID().toString().take(8)
    private val namespace = "alloy-config-$suffix"
    private val rbacName = "alloy-config-$suffix"
    private val client: KubernetesClient = SharedK3s.client()
    private var alloy: GenericContainer<*>? = null

    override fun additionalTestModules(): List<Module> = listOf(module { single { TemplateService(get()) } })

    /**
     * Runs every cleanup step even when one fails, so one failure does not leak the rest, and closes
     * the client last. The first failure is thrown, with the others attached as suppressed.
     */
    @AfterEach
    fun cleanUp() {
        val steps: List<() -> Unit> =
            listOf(
                { alloy?.stop() },
                {
                    client
                        .rbac()
                        .clusterRoleBindings()
                        .withName(rbacName)
                        .delete()
                },
                {
                    client
                        .rbac()
                        .clusterRoles()
                        .withName(rbacName)
                        .delete()
                },
                { client.namespaces().withName(namespace).delete() },
            )
        val failures =
            try {
                steps.mapNotNull { step -> runCatching(step).exceptionOrNull() }
            } finally {
                client.close()
            }
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    @Test
    fun `the rendered config loads on K3s, and a labelled pod reaches kubernetes_pods with its meta label`() {
        getKoin().get<ClusterStateManager>().replace(
            ClusterState(
                name = "alloy-config",
                initConfig = InitConfig(target = AwsInitConfig(), tenant = "acme"),
                target = TestProfiles.awsTarget(),
            ),
        )
        val builder = PyroscopeManifestBuilder(getKoin().get())
        SharedK3s.createNamespace(namespace)
        val token = serviceAccountToken(builder)
        val node =
            client
                .nodes()
                .list()
                .items
                .single()
        val nodeAddress =
            node.status.addresses
                .first { it.type == "InternalIP" }
                .address
        startLabelledPod()

        val container = startAlloy(builder, token, node.metadata.name, nodeAddress)
        val api = AlloyComponentApi("http://${container.host}:${container.getMappedPort(API_PORT)}")

        val health =
            pollUntilOrThrow(
                what = "every component and the naming module's components healthy",
                timeout = WAIT,
                interval = POLL,
                done = { it.second.isNotEmpty() && (it.first + it.second).values.all { state -> state == "healthy" } },
            ) { api.health() to api.health(MODULE_INSTANCE) }
        assertThat(health.first).containsKeys(MODULE_INSTANCE, "pyroscope.ebpf.instance", "discovery.kubernetes.pods")

        val podTargets =
            pollUntilOrThrow(
                what = "the labelled pod of $namespace in kubernetes_pods' output",
                timeout = WAIT,
                interval = POLL,
                done = { targets: List<Map<String, String>> -> targets.any { it["__meta_kubernetes_namespace"] == namespace } },
            ) { api.exportedTargets("discovery.relabel.kubernetes_pods") }
        assertThat(podTargets.filter { it["__meta_kubernetes_namespace"] == namespace })
            .allSatisfy { assertThat(it).containsEntry(POD_LABEL, PROFILE_SERVICE) }
    }

    /**
     * A token for a service account in the test's namespace, bound to the ClusterRole's rules the
     * builder renders (under a name of the test's own, since the shared cluster is shared).
     */
    private fun serviceAccountToken(builder: PyroscopeManifestBuilder): String {
        client
            .serviceAccounts()
            .inNamespace(namespace)
            .resource(
                ServiceAccountBuilder()
                    .withNewMetadata()
                    .withName(SERVICE_ACCOUNT)
                    .endMetadata()
                    .build(),
            ).create()
        SharedK3s.awaitServiceAccount(client, namespace, SERVICE_ACCOUNT) { SharedK3s.logTail() }
        client
            .resource(
                ClusterRoleBuilder(builder.buildEbpfClusterRole())
                    .editMetadata()
                    .withName(rbacName)
                    .endMetadata()
                    .build(),
            ).create()
        client
            .resource(
                ClusterRoleBindingBuilder()
                    .withNewMetadata()
                    .withName(rbacName)
                    .endMetadata()
                    .withNewRoleRef()
                    .withApiGroup("rbac.authorization.k8s.io")
                    .withKind("ClusterRole")
                    .withName(rbacName)
                    .endRoleRef()
                    .addNewSubject()
                    .withKind("ServiceAccount")
                    .withName(SERVICE_ACCOUNT)
                    .withNamespace(namespace)
                    .endSubject()
                    .build(),
            ).create()
        return client
            .serviceAccounts()
            .inNamespace(namespace)
            .withName(SERVICE_ACCOUNT)
            .tokenRequest(
                TokenRequestBuilder()
                    .withNewSpec()
                    .withExpirationSeconds(TOKEN_SECONDS)
                    .endSpec()
                    .build(),
            ).status.token
    }

    private fun startLabelledPod() {
        client
            .pods()
            .inNamespace(namespace)
            .resource(
                PodBuilder()
                    .withNewMetadata()
                    .withName("labelled")
                    .addToLabels("easydblab/profile-service", PROFILE_SERVICE)
                    .endMetadata()
                    .withNewSpec()
                    .addNewContainer()
                    .withName("sleeper")
                    .withImage(SharedK3s.BUSYBOX_IMAGE)
                    .withImagePullPolicy("IfNotPresent")
                    .withCommand("sleep", "3600")
                    .endContainer()
                    .endSpec()
                    .build(),
            ).create()
    }

    private fun startAlloy(
        builder: PyroscopeManifestBuilder,
        token: String,
        nodeName: String,
        nodeAddress: String,
    ): GenericContainer<*> {
        val configDir = PyroscopeManifestBuilder.ALLOY_CONFIG_DIR
        val ca = Base64.getDecoder().decode(client.configuration.caCertData)
        val container =
            GenericContainer(DockerImageName.parse(PyroscopeManifestBuilder.ALLOY_IMAGE))
                .withPrivilegedMode(true)
                .withCreateContainerCmdModifier { cmd ->
                    checkNotNull(cmd.hostConfig) { "the create command has no host config" }.withPidMode("host")
                }.withExtraHost(API_SERVER_NAME, nodeAddress)
                .withEnv("KUBERNETES_SERVICE_HOST", API_SERVER_NAME)
                .withEnv("KUBERNETES_SERVICE_PORT", API_SERVER_PORT)
                .withEnv("HOSTNAME", nodeName)
                .withEnv("CLUSTER_NAME", "alloy-config")
                .withEnv("PYROSCOPE_WRITE_URL", "http://127.0.0.1:4040")
                .withEnv("TENANT", "acme")
                .withCopyToContainer(Transferable.of(token), "$SERVICE_ACCOUNT_DIR/token")
                .withCopyToContainer(Transferable.of(ca), "$SERVICE_ACCOUNT_DIR/ca.crt")
                .withCopyToContainer(Transferable.of(namespace), "$SERVICE_ACCOUNT_DIR/namespace")
                .withCommand("run", "--server.http.listen-addr=0.0.0.0:$API_PORT", "$configDir/config.alloy")
                .withExposedPorts(API_PORT)
                .waitingFor(Wait.forHttp("/-/ready").forPort(API_PORT).forStatusCode(200))
        builder.buildEbpfConfigMap().data.forEach { (name, text) ->
            container.withCopyToContainer(Transferable.of(text), "$configDir/$name")
        }
        alloy = container
        container.start()
        return container
    }
}
