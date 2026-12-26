package com.rustyrazorblade.easydblab.configuration.pyroscope

import com.rustyrazorblade.easydblab.SharedK3s
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import io.fabric8.kubernetes.api.model.EnvVar
import io.fabric8.kubernetes.api.model.EnvVarBuilder
import io.fabric8.kubernetes.api.model.Pod
import io.fabric8.kubernetes.api.model.apps.Deployment
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder
import io.fabric8.kubernetes.client.Config
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.testcontainers.containers.Container
import org.testcontainers.containers.GenericContainer
import org.testcontainers.images.builder.Transferable
import org.testcontainers.k3s.K3sContainer
import java.time.Duration

/**
 * Runs the real `edl_patch_pyroscope` from `edl-kit-lib.sh` against deployments in a K3s cluster,
 * and reads back what Kubernetes made of the strategic merge patch.
 *
 * The Java agent's `hostname` label is `$(EDL_NODE_NAME)`, which Kubernetes expands only when
 * `EDL_NODE_NAME` comes earlier in the container's env; otherwise the pod gets the literal text.
 * Each case is one starting env shape, one of them a chart that already sets `JAVA_TOOL_OPTIONS`;
 * for every shape the merged deployment and the running pod must hold the same facts.
 *
 * The function patches namespace `default`, so the class starts a K3s of its own rather than
 * sharing [SharedK3s]'s cluster. The script runs, as on the control node, in bash with kubectl: a
 * container in the K3s container's network namespace, so the cluster's own kubeconfig reaches it.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PyroscopePatchIntegrationTest {
    /** One starting shape of the patched container's env. */
    data class EnvShape(
        val deployment: String,
        val env: List<EnvVar>,
    ) {
        override fun toString() = deployment
    }

    companion object {
        private const val KIT_LIB_RESOURCE = "/com/rustyrazorblade/easydblab/configuration/edl-kit-lib.sh"
        private const val KIT_LIB_PATH = "/edl/edl-kit-lib.sh"
        private const val KUBECONFIG_PATH = "/edl/kubeconfig"
        private const val K3S_KUBECONFIG = "/etc/rancher/k3s/k3s.yaml"

        /** bash and a kubectl of the cluster's minor release. */
        private const val TOOLS_IMAGE = "alpine/k8s:1.35.1"
        private const val NAMESPACE = "default"
        private const val CONTAINER = "app"
        private const val APP = "probe-app"
        private const val OTHER_ENV = "OTHER_SETTING"
        private const val OTHER_VALUE = "kept"
        private const val PROFILE_SERVICE_LABEL = "easydblab/profile-service"
        private const val GATE_KEY = "easydblab/awaiting-profiler-patch"
        private val GATE_HOLD: Duration = Duration.ofSeconds(15)

        private val ROLLOUT_TIMEOUT: Duration = Duration.ofSeconds(120)
        private val POLL_INTERVAL: Duration = Duration.ofMillis(500)

        @JvmStatic
        fun shapes(): List<EnvShape> =
            listOf(
                EnvShape("other-env-only", listOf(env(OTHER_ENV, OTHER_VALUE))),
                EnvShape(
                    "agent-options-already-set",
                    listOf(env("JAVA_TOOL_OPTIONS", "-Dchart.option=1"), env(OTHER_ENV, OTHER_VALUE)),
                ),
            )

        private fun env(
            name: String,
            value: String,
        ): EnvVar = EnvVarBuilder().withName(name).withValue(value).build()
    }

    private val k3s: K3sContainer = SharedK3s.newContainer(SharedK3s.BUSYBOX_IMAGE)
    private lateinit var tools: GenericContainer<*>
    private lateinit var client: KubernetesClient
    private lateinit var nodeName: String

    @BeforeAll
    fun start() {
        k3s.start()
        SharedK3s.awaitSchedulable(k3s)
        client = KubernetesClientBuilder().withConfig(Config.fromKubeconfig(k3s.kubeConfigYaml)).build()
        SharedK3s.awaitServiceAccount(client, NAMESPACE) { k3s.logs }
        nodeName =
            client
                .nodes()
                .list()
                .items
                .single()
                .metadata.name
        val kubeconfig = k3s.copyFileFromContainer(K3S_KUBECONFIG) { it.readBytes() }
        val kitLib =
            checkNotNull(javaClass.getResourceAsStream(KIT_LIB_RESOURCE)) { "$KIT_LIB_RESOURCE is not packaged" }
                .use { it.readBytes() }
        tools =
            GenericContainer(TOOLS_IMAGE)
                .withNetworkMode("container:${k3s.containerId}")
                .withCreateContainerCmdModifier { it.withEntrypoint("tail", "-f", "/dev/null") }
                .withCopyToContainer(Transferable.of(kubeconfig), KUBECONFIG_PATH)
                .withCopyToContainer(Transferable.of(kitLib), KIT_LIB_PATH)
                .withEnv("KUBECONFIG", KUBECONFIG_PATH)
                .withEnv("PYROSCOPE_URL", "http://pyroscope.invalid:4040")
                .withEnv("TENANT", "default")
        tools.start()
    }

    @AfterAll
    fun stop() {
        if (::tools.isInitialized) tools.stop()
        if (::client.isInitialized) client.close()
        k3s.stop()
    }

    @ParameterizedTest
    @MethodSource("shapes")
    fun `the patched pod carries the profile service label and its own node name in the agent's labels`(shape: EnvShape) {
        client.resource(deployment(shape)).create()

        val patch = patch(shape.deployment)
        assertThat(patch.exitCode).describedAs("patch stderr: ${patch.stderr}").isZero()

        val merged = awaitRollout(shape.deployment)
        assertThat(merged.spec.template.metadata.labels).containsEntry(PROFILE_SERVICE_LABEL, APP)
        val env =
            merged.spec.template.spec.containers
                .single { it.name == CONTAINER }
                .env
        val names = env.map { it.name }
        assertThat(names).contains("EDL_NODE_NAME", "JAVA_TOOL_OPTIONS", OTHER_ENV)
        assertThat(names.indexOf("EDL_NODE_NAME"))
            .describedAs("merged env order $names")
            .isLessThan(names.indexOf("JAVA_TOOL_OPTIONS"))
        assertThat(
            env
                .single { it.name == "EDL_NODE_NAME" }
                .valueFrom.fieldRef.fieldPath,
        ).isEqualTo("spec.nodeName")

        val pod = runningPod(shape.deployment)
        val agentOptions = printenv(pod, "JAVA_TOOL_OPTIONS")
        assertThat(agentOptions).contains("hostname=$nodeName,profiler=asprof").doesNotContain("$(")
        assertThat(printenv(pod, OTHER_ENV)).isEqualTo(OTHER_VALUE)
    }

    @Test
    fun `a gated first install never runs a pod until the patch lifts the gate`() {
        val name = "gated-first-install"
        val gated = deployment(EnvShape(name, listOf(env(OTHER_ENV, OTHER_VALUE))))
        gated.spec.template.spec.nodeSelector = mapOf(GATE_KEY to "true")
        client.resource(gated).create()

        val pending = awaitPodPhase(name, "Pending")
        assertThat(pending.metadata.labels).doesNotContainKey(PROFILE_SERVICE_LABEL)
        // Held for a while: the scheduler has had its chance and the pod is still not running.
        Thread.sleep(GATE_HOLD.toMillis())
        assertThat(podsOf(name)).isNotEmpty.allSatisfy { assertThat(it.status?.phase).isEqualTo("Pending") }

        val patch = patch(name)
        assertThat(patch.exitCode).describedAs("patch stderr: ${patch.stderr}").isZero()

        val merged = awaitRollout(name)
        assertThat(
            merged.spec.template.spec.nodeSelector
                .orEmpty(),
        ).doesNotContainKey(GATE_KEY)
        assertThat(merged.spec.template.metadata.labels).containsEntry(PROFILE_SERVICE_LABEL, APP)
        assertThat(runningPod(name).metadata.labels).containsEntry(PROFILE_SERVICE_LABEL, APP)
    }

    /** Runs `edl_patch_pyroscope` on [deployment] in bash in the tools container, with the kit library sourced. */
    private fun patch(deployment: String): Container.ExecResult =
        tools.execInContainer(
            "bash",
            "-c",
            ". $KIT_LIB_PATH && edl_patch_pyroscope \"\$1\" $CONTAINER $APP lab-1 worker",
            "patch",
            deployment,
        )

    private fun printenv(
        pod: Pod,
        name: String,
    ): String {
        val result = tools.execInContainer("kubectl", "exec", "-n", NAMESPACE, pod.metadata.name, "--", "printenv", name)
        assertThat(result.exitCode).describedAs("printenv $name stderr: ${result.stderr}").isZero()
        return result.stdout.trim()
    }

    private fun deployment(shape: EnvShape): Deployment =
        DeploymentBuilder()
            .withNewMetadata()
            .withName(shape.deployment)
            .withNamespace(NAMESPACE)
            .endMetadata()
            .withNewSpec()
            .withReplicas(1)
            .withNewSelector()
            .addToMatchLabels("app", shape.deployment)
            .endSelector()
            .withNewTemplate()
            .withNewMetadata()
            .addToLabels("app", shape.deployment)
            .endMetadata()
            .withNewSpec()
            .withTerminationGracePeriodSeconds(0L)
            .addNewContainer()
            .withName(CONTAINER)
            .withImage(SharedK3s.BUSYBOX_IMAGE)
            .withImagePullPolicy("IfNotPresent")
            .withCommand("sleep", "3600")
            .withEnv(shape.env)
            .endContainer()
            .endSpec()
            .endTemplate()
            .endSpec()
            .build()

    private fun podsOf(name: String): List<Pod> =
        client
            .pods()
            .inNamespace(NAMESPACE)
            .withLabel("app", name)
            .list()
            .items
            .filter { it.metadata.deletionTimestamp == null }

    private fun awaitPodPhase(
        name: String,
        phase: String,
    ): Pod =
        pollUntilOrThrow(
            what = "a $phase pod of $name",
            timeout = ROLLOUT_TIMEOUT,
            interval = POLL_INTERVAL,
            done = { pods: List<Pod> -> pods.any { it.status?.phase == phase } },
        ) { podsOf(name) }.first { it.status?.phase == phase }

    /** The deployment once its patched generation is the only one running. */
    private fun awaitRollout(name: String): Deployment =
        pollUntilOrThrow(
            what = "deployment $name to roll out its patched pod",
            timeout = ROLLOUT_TIMEOUT,
            interval = POLL_INTERVAL,
            done = { d: Deployment? -> d != null && rolledOut(d) },
        ) {
            client
                .apps()
                .deployments()
                .inNamespace(NAMESPACE)
                .withName(name)
                .get()
        }
            ?: error("deployment $name is gone")

    private fun rolledOut(d: Deployment): Boolean {
        val status = d.status ?: return false
        return d.metadata.generation > 1 &&
            (status.observedGeneration ?: 0) >= d.metadata.generation &&
            status.updatedReplicas == 1 &&
            status.availableReplicas == 1 &&
            status.replicas == 1
    }

    /** The one running pod of the patched template; the old pod is gone or terminating. */
    private fun runningPod(name: String): Pod =
        pollUntilOrThrow(
            what = "the running patched pod of $name",
            timeout = ROLLOUT_TIMEOUT,
            interval = POLL_INTERVAL,
            done = { pods: List<Pod> -> pods.size == 1 },
        ) {
            client
                .pods()
                .inNamespace(NAMESPACE)
                .withLabel("app", name)
                .list()
                .items
                .filter { it.metadata.deletionTimestamp == null && it.status?.phase == "Running" }
        }.single()
}
