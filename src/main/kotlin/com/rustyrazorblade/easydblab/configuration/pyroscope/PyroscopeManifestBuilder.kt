package com.rustyrazorblade.easydblab.configuration.pyroscope

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.controlPlaneDeployment
import com.rustyrazorblade.easydblab.configuration.hostNetworked
import io.fabric8.kubernetes.api.model.ConfigMap
import io.fabric8.kubernetes.api.model.ConfigMapBuilder
import io.fabric8.kubernetes.api.model.ConfigMapVolumeSourceBuilder
import io.fabric8.kubernetes.api.model.Container
import io.fabric8.kubernetes.api.model.ContainerBuilder
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.api.model.HostPathVolumeSourceBuilder
import io.fabric8.kubernetes.api.model.SecurityContextBuilder
import io.fabric8.kubernetes.api.model.Service
import io.fabric8.kubernetes.api.model.ServiceAccount
import io.fabric8.kubernetes.api.model.ServiceAccountBuilder
import io.fabric8.kubernetes.api.model.ServiceBuilder
import io.fabric8.kubernetes.api.model.VolumeMountBuilder
import io.fabric8.kubernetes.api.model.apps.DaemonSet
import io.fabric8.kubernetes.api.model.apps.DaemonSetBuilder
import io.fabric8.kubernetes.api.model.rbac.ClusterRole
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBinding
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBindingBuilder
import io.fabric8.kubernetes.api.model.rbac.ClusterRoleBuilder

/**
 * Builds all Pyroscope K8s resources as typed Fabric8 objects.
 *
 * Creates the Pyroscope server (Deployment + Service + ConfigMap) for continuous profiling storage,
 * and the Grafana Alloy eBPF agent (DaemonSet + ConfigMap) that collects CPU profiles from all nodes.
 *
 * @property templateService Used for loading config files from classpath resources
 */
class PyroscopeManifestBuilder(
    private val templateService: TemplateService,
) {
    companion object {
        private const val NAMESPACE = "default"

        // Pyroscope server constants
        private const val SERVER_APP_LABEL = Constants.K8s.PYROSCOPE_APP_LABEL
        private const val SERVER_CONFIGMAP_NAME = "pyroscope-config"
        const val SERVER_IMAGE = "grafana/pyroscope:2.3.1"
        const val SERVER_PORT = 4040

        /** The server's data directory on the control node: the v2 metastore index and Raft state. */
        const val DATA_HOST_PATH = "/mnt/db1/pyroscope"

        /** Where [DATA_HOST_PATH] is mounted in the server container; config.yaml names paths under it. */
        private const val DATA_MOUNT_PATH = "/data"

        @Suppress("MagicNumber")
        const val PYROSCOPE_UID = 10001L

        // eBPF agent constants
        private const val EBPF_APP_LABEL = "pyroscope-ebpf"
        private const val EBPF_CONFIGMAP_NAME = "pyroscope-ebpf-config"

        /** The Alloy release the eBPF agent runs; the Alloy integration tests start the same image. */
        const val ALLOY_IMAGE = "grafana/alloy:v1.20.0"

        /** Where the DaemonSet mounts the agent ConfigMap; config.alloy imports the naming module from here. */
        const val ALLOY_CONFIG_DIR = "/etc/alloy"

        /** The naming module config.alloy imports (L1 of the profiling-senders change). */
        const val PROCESS_NAMES_FILE = "process-names.alloy"

        /** The Alloy configuration the agent runs. */
        private const val AGENT_CONFIG_FILE = "config.alloy"

        /** Every file of the agent ConfigMap, each a packaged resource of the same name. */
        private val AGENT_CONFIG_FILES = listOf(AGENT_CONFIG_FILE, PROCESS_NAMES_FILE)
        private const val ALLOY_PORT = 12345

        // RBAC constants — the Alloy `discovery.kubernetes` component lists pods on the
        // node so eBPF samples can be attributed to a pod/container/service_name.
        private const val EBPF_SERVICE_ACCOUNT_NAME = "pyroscope-ebpf"
        private const val EBPF_CLUSTER_ROLE_NAME = "pyroscope-ebpf"
    }

    /**
     * Builds all Pyroscope K8s resources in apply order (server + eBPF agent).
     *
     * @param telemetryRedirect When non-null, the eBPF agent writes profiles to this external
     *   stack instead of the in-cluster server. Passing it here keeps [buildAllResources] valid in
     *   redirect mode even though a redirect cluster normally deploys only [buildAgentResources].
     * @return List of: server ConfigMap, server Service, server Deployment,
     *   eBPF ServiceAccount, eBPF ClusterRole, eBPF ClusterRoleBinding,
     *   eBPF ConfigMap, eBPF DaemonSet
     */
    fun buildAllResources(telemetryRedirect: TelemetryRedirect? = null): List<HasMetadata> =
        buildServerResources() + buildAgentResources(telemetryRedirect)

    /**
     * Builds the Pyroscope server resources (ConfigMap, Service, Deployment).
     *
     * A redirect cluster ships profiles to an external Pyroscope and never stands up this server,
     * so the observability stack deploys these only in local mode.
     */
    fun buildServerResources(): List<HasMetadata> =
        listOf(
            buildServerConfigMap(),
            buildServerService(),
            buildServerDeployment(),
        )

    /**
     * Builds the Grafana Alloy eBPF agent resources (RBAC, ConfigMap, DaemonSet).
     *
     * The agent runs on every node in both modes; its write URL is the only thing that changes
     * under redirect, injected as the DaemonSet's `PYROSCOPE_WRITE_URL` env var by
     * [buildEbpfDaemonSet].
     */
    fun buildAgentResources(telemetryRedirect: TelemetryRedirect? = null): List<HasMetadata> =
        listOf(
            buildEbpfServiceAccount(),
            buildEbpfClusterRole(),
            buildEbpfClusterRoleBinding(),
            buildEbpfConfigMap(),
            buildEbpfDaemonSet(telemetryRedirect),
        )

    /**
     * Builds the ServiceAccount used by the Alloy eBPF DaemonSet.
     *
     * Required so the `discovery.kubernetes` component in config.alloy can list pods
     * to attribute eBPF samples to the owning pod/container/service_name.
     */
    fun buildEbpfServiceAccount(): ServiceAccount =
        ServiceAccountBuilder()
            .withNewMetadata()
            .withName(EBPF_SERVICE_ACCOUNT_NAME)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", EBPF_APP_LABEL)
            .endMetadata()
            .build()

    /**
     * Builds the ClusterRole granting the eBPF agent read access to pods.
     *
     * `discovery.kubernetes` with `role = "pod"` needs list/watch on pods cluster-wide
     * (scoped per-node at query time via a field selector) to resolve container id → pod.
     */
    fun buildEbpfClusterRole(): ClusterRole =
        ClusterRoleBuilder()
            .withNewMetadata()
            .withName(EBPF_CLUSTER_ROLE_NAME)
            .addToLabels("app.kubernetes.io/name", EBPF_APP_LABEL)
            .endMetadata()
            .addNewRule()
            .withApiGroups("")
            .withResources("pods")
            .withVerbs("get", "watch", "list")
            .endRule()
            .build()

    /**
     * Builds the ClusterRoleBinding linking the eBPF ServiceAccount to its ClusterRole.
     */
    fun buildEbpfClusterRoleBinding(): ClusterRoleBinding =
        ClusterRoleBindingBuilder()
            .withNewMetadata()
            .withName(EBPF_CLUSTER_ROLE_NAME)
            .addToLabels("app.kubernetes.io/name", EBPF_APP_LABEL)
            .endMetadata()
            .withNewRoleRef()
            .withApiGroup("rbac.authorization.k8s.io")
            .withKind("ClusterRole")
            .withName(EBPF_CLUSTER_ROLE_NAME)
            .endRoleRef()
            .addNewSubject()
            .withKind("ServiceAccount")
            .withName(EBPF_SERVICE_ACCOUNT_NAME)
            .withNamespace(NAMESPACE)
            .endSubject()
            .build()

    /**
     * Builds the Pyroscope server ConfigMap containing config.yaml.
     */
    fun buildServerConfigMap(): ConfigMap =
        ConfigMapBuilder()
            .withNewMetadata()
            .withName(SERVER_CONFIGMAP_NAME)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", SERVER_APP_LABEL)
            .endMetadata()
            .addToData(
                "config.yaml",
                templateService
                    .fromResource(
                        PyroscopeManifestBuilder::class.java,
                        "config.yaml",
                    ).substitute(),
            ).build()

    /**
     * Builds the Pyroscope ClusterIP Service on port 4040.
     */
    fun buildServerService(): Service =
        ServiceBuilder()
            .withNewMetadata()
            .withName(SERVER_APP_LABEL)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", SERVER_APP_LABEL)
            .endMetadata()
            .withNewSpec()
            .withType("ClusterIP")
            .addNewPort()
            .withName("http")
            .withPort(SERVER_PORT)
            .withNewTargetPort(SERVER_PORT)
            .withProtocol("TCP")
            .endPort()
            .addToSelector("app.kubernetes.io/name", SERVER_APP_LABEL)
            .endSpec()
            .build()

    /**
     * Builds the Pyroscope server Deployment.
     *
     * Runs on the control plane node with hostNetwork enabled. Profiles are stored in S3 under
     * `pyroscope` in the account bucket (configured at build time via TemplateService);
     * the v2 metastore index lives on the node at [DATA_HOST_PATH], so a pod restart keeps it.
     *
     * A startup probe holds liveness off until `/ready` first passes, because Pyroscope 2 takes
     * tens of seconds to start; see [Constants.PyroscopeProbes].
     */
    fun buildServerDeployment() =
        controlPlaneDeployment(SERVER_APP_LABEL, NAMESPACE) {
            hostNetworked()
                .withContainers(buildServerContainer())
                .addNewVolume()
                .withName("config")
                .withConfigMap(
                    ConfigMapVolumeSourceBuilder()
                        .withName(SERVER_CONFIGMAP_NAME)
                        .build(),
                ).endVolume()
                .addNewVolume()
                .withName("data")
                .withHostPath(
                    HostPathVolumeSourceBuilder()
                        .withPath(DATA_HOST_PATH)
                        .withType("DirectoryOrCreate")
                        .build(),
                ).endVolume()
        }

    private fun buildServerContainer(): Container =
        ContainerBuilder()
            .withName(SERVER_APP_LABEL)
            .withImage(SERVER_IMAGE)
            .withArgs("-config.file=/etc/pyroscope/config.yaml")
            .addNewPort()
            .withContainerPort(SERVER_PORT)
            .withHostPort(SERVER_PORT)
            .withProtocol("TCP")
            .endPort()
            .addNewVolumeMount()
            .withName("config")
            .withMountPath("/etc/pyroscope")
            .endVolumeMount()
            .addNewVolumeMount()
            .withName("data")
            .withMountPath(DATA_MOUNT_PATH)
            .endVolumeMount()
            .withNewStartupProbe()
            .withNewHttpGet()
            .withPath("/ready")
            .withNewPort(SERVER_PORT)
            .endHttpGet()
            .withPeriodSeconds(Constants.PyroscopeProbes.STARTUP_PERIOD_SECONDS)
            .withFailureThreshold(Constants.PyroscopeProbes.STARTUP_FAILURE_THRESHOLD)
            .endStartupProbe()
            .withNewLivenessProbe()
            .withNewHttpGet()
            .withPath("/ready")
            .withNewPort(SERVER_PORT)
            .endHttpGet()
            .withPeriodSeconds(Constants.PyroscopeProbes.LIVENESS_PERIOD_SECONDS)
            .endLivenessProbe()
            .withNewReadinessProbe()
            .withNewHttpGet()
            .withPath("/ready")
            .withNewPort(SERVER_PORT)
            .endHttpGet()
            .withPeriodSeconds(Constants.PyroscopeProbes.READINESS_PERIOD_SECONDS)
            .endReadinessProbe()
            .build()

    /**
     * Builds the eBPF agent ConfigMap containing config.alloy and the naming module it imports,
     * [PROCESS_NAMES_FILE]. The DaemonSet mounts the whole ConfigMap at [ALLOY_CONFIG_DIR], so
     * config.alloy finds the module beside it.
     *
     * config.alloy carries no `__KEY__` placeholders: the cluster name and the Pyroscope write URL
     * are read at runtime from the `CLUSTER_NAME` and `PYROSCOPE_WRITE_URL` env vars set on the
     * DaemonSet ([buildEbpfDaemonSet]). This is deliberate — Alloy's own `__meta_kubernetes_*`
     * labels collide with the `__`/`__` template delimiters, so a build-time substitution of those
     * two values silently left them unresolved. `substitute()` runs with no resolvable variables
     * and leaves the Alloy meta labels untouched.
     */
    fun buildEbpfConfigMap(): ConfigMap =
        ConfigMapBuilder()
            .withNewMetadata()
            .withName(EBPF_CONFIGMAP_NAME)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", EBPF_APP_LABEL)
            .endMetadata()
            .addToData(AGENT_CONFIG_FILES.associateWith(::renderAgentFile))
            .build()

    private fun renderAgentFile(name: String): String =
        templateService.fromResource(PyroscopeManifestBuilder::class.java, name).substitute()

    /**
     * The full Pyroscope write URL for the eBPF agent: the external ingest URL under redirect,
     * otherwise the in-cluster server on the control node.
     */
    private fun resolvePyroscopeWriteUrl(telemetryRedirect: TelemetryRedirect?): String {
        if (telemetryRedirect != null) return telemetryRedirect.profiles
        val controlNodeIp = templateService.buildContextVariables()["CONTROL_NODE_IP"].orEmpty()
        return "http://$controlNodeIp:$SERVER_PORT"
    }

    /**
     * The `cluster` label every eBPF profile carries — the origin-identity mechanism that keeps two
     * redirected clusters apart on one shared stack. Fail fast rather than let it degrade to an empty
     * label: an unlabeled profile stream defeats the whole point of redirect. Never blank for a real
     * cluster, since it is `"$name-$clusterId"`.
     */
    private fun resolveClusterName(): String {
        val clusterName = templateService.buildContextVariables()["CLUSTER_NAME"].orEmpty()
        check(clusterName.isNotBlank()) {
            "CLUSTER_NAME is blank; eBPF profiles would ship with no cluster label, making a " +
                "redirected cluster indistinguishable from another on the shared observability stack."
        }
        return clusterName
    }

    /**
     * Builds the eBPF agent DaemonSet.
     *
     * Runs Grafana Alloy with pyroscope.ebpf on all nodes (tolerates everything).
     * Requires hostPID and privileged mode for eBPF access. Uses the
     * [EBPF_SERVICE_ACCOUNT_NAME] ServiceAccount so the `discovery.kubernetes`
     * component can list pods and attribute samples to pod/container/service_name.
     *
     * The `CLUSTER_NAME`, `PYROSCOPE_WRITE_URL` and `TENANT` env vars feed the matching
     * `sys.env(...)` reads in config.alloy. Under redirect the write URL points at the external
     * Pyroscope; the tenant, read from the cluster-config ConfigMap, is sent either way.
     *
     * @param telemetryRedirect when non-null, profiles are written to [TelemetryRedirect.profiles].
     */
    @Suppress("LongMethod")
    fun buildEbpfDaemonSet(telemetryRedirect: TelemetryRedirect? = null): DaemonSet =
        DaemonSetBuilder()
            .withNewMetadata()
            .withName(EBPF_APP_LABEL)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", EBPF_APP_LABEL)
            .endMetadata()
            .withNewSpec()
            .withNewSelector()
            .addToMatchLabels("app.kubernetes.io/name", EBPF_APP_LABEL)
            .endSelector()
            .withNewTemplate()
            .withNewMetadata()
            .addToLabels("app.kubernetes.io/name", EBPF_APP_LABEL)
            .endMetadata()
            .withNewSpec()
            .withServiceAccountName(EBPF_SERVICE_ACCOUNT_NAME)
            .hostNetworked()
            .withHostPID(true)
            .addNewToleration()
            .withOperator("Exists")
            .endToleration()
            .addNewContainer()
            .withName("alloy")
            .withImage(ALLOY_IMAGE)
            .withArgs(
                "run",
                "--server.http.listen-addr=0.0.0.0:$ALLOY_PORT",
                "$ALLOY_CONFIG_DIR/$AGENT_CONFIG_FILE",
            ).addNewEnv()
            .withName("HOSTNAME")
            .withNewValueFrom()
            .withNewFieldRef()
            .withFieldPath("spec.nodeName")
            .endFieldRef()
            .endValueFrom()
            .endEnv()
            .addNewEnv()
            .withName("CLUSTER_NAME")
            .withValue(resolveClusterName())
            .endEnv()
            .addNewEnv()
            .withName("PYROSCOPE_WRITE_URL")
            .withValue(resolvePyroscopeWriteUrl(telemetryRedirect))
            .endEnv()
            .addNewEnv()
            .withName("TENANT")
            .withNewValueFrom()
            .withNewConfigMapKeyRef()
            .withName("cluster-config")
            .withKey("tenant")
            .endConfigMapKeyRef()
            .endValueFrom()
            .endEnv()
            .withSecurityContext(
                SecurityContextBuilder()
                    .withPrivileged(true)
                    .withRunAsUser(0L)
                    .withRunAsGroup(0L)
                    .build(),
            ).addToVolumeMounts(
                VolumeMountBuilder()
                    .withName("config")
                    .withMountPath(ALLOY_CONFIG_DIR)
                    .withReadOnly(true)
                    .build(),
                VolumeMountBuilder()
                    .withName("sym-cache")
                    .withMountPath("/tmp/symb-cache")
                    .build(),
            ).endContainer()
            .addNewVolume()
            .withName("config")
            .withConfigMap(
                ConfigMapVolumeSourceBuilder()
                    .withName(EBPF_CONFIGMAP_NAME)
                    .build(),
            ).endVolume()
            .addNewVolume()
            .withName("sym-cache")
            .withNewEmptyDir()
            .endEmptyDir()
            .endVolume()
            .endSpec()
            .endTemplate()
            .endSpec()
            .build()
}
