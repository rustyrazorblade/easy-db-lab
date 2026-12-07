package com.rustyrazorblade.easydblab.configuration.otel

import com.charleskorn.kaml.Yaml
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.CniMode
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.hostNetworked
import io.fabric8.kubernetes.api.model.ConfigMap
import io.fabric8.kubernetes.api.model.ConfigMapBuilder
import io.fabric8.kubernetes.api.model.ConfigMapVolumeSourceBuilder
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.api.model.HostPathVolumeSourceBuilder
import io.fabric8.kubernetes.api.model.Quantity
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
import io.fabric8.kubernetes.client.KubernetesClient
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.builtins.ListSerializer

/**
 * Builds all OpenTelemetry Collector K8s resources as typed Fabric8 objects.
 *
 * Creates a DaemonSet that runs on all nodes with hostNetwork, collecting
 * host metrics, Prometheus scrapes (Beyla, ebpf_exporter, YACE, kube-state-metrics),
 * the Cilium agent/operator/Hubble scrapes when the cluster's CNI is Cilium,
 * plus dynamic per-workload scrape jobs from the metrics registry ConfigMaps,
 * file-based logs (system, Cassandra, ClickHouse), and OTLP.
 * Exports metrics to Mimir, logs to Loki and traces to Tempo, each with the cluster's tenant.
 *
 * Config uses OTel runtime env expansion (`${env:HOSTNAME}`, `${env:CLUSTER_NAME}`,
 * `${env:TENANT}`), not `__KEY__` template substitution. `CLUSTER_NAME` and `TENANT` come from the
 * cluster-config ConfigMap.
 *
 * @property templateService Used for loading config files from classpath resources
 */
class OtelManifestBuilder(
    private val templateService: TemplateService,
) {
    companion object {
        private val log = KotlinLogging.logger {}
        private val NAMESPACE = Constants.K8s.NAMESPACE
        private const val APP_LABEL = Constants.K8s.OTEL_COLLECTOR_APP_LABEL
        private const val CONFIGMAP_NAME = "otel-collector-config"
        private const val CONFIG_DATA_KEY = "otel-collector-config.yaml"
        private const val IMAGE = "otel/opentelemetry-collector-contrib:${Constants.OtelCollector.VERSION}"
        private const val SERVICE_ACCOUNT_NAME = "otel-collector"
        private const val CLUSTER_ROLE_NAME = "otel-collector"
        private const val LIVENESS_INITIAL_DELAY = 10
        private const val LIVENESS_PERIOD = 30
        private const val READINESS_INITIAL_DELAY = 5
        private const val READINESS_PERIOD = 10
        private val WORKLOAD_METRICS_LABEL = Constants.K8s.WORKLOAD_METRICS_LABEL
        private const val SCRAPE_INTERVAL = "15s"

        /**
         * The collector's memory limit. The exporter queues are bounded so that all three, full,
         * fit inside it (see the sizing comment in `otel-collector-config.yaml`, issue 1002): with
         * every backend down and every queue full, 0.161.0 measured a 2.3-2.7 GB heap and 3.2 GB
         * resident. 4 GiB is a quarter of the smallest default node this DaemonSet runs on (16 GiB).
         * Without a limit the pod was BestEffort, and a backlog grew it to 12.2 GB on an app node.
         */
        const val MEMORY_LIMIT = "4Gi"

        /** What an idle-to-busy collector uses with empty queues, so the scheduler reserves it. */
        const val MEMORY_REQUEST = "512Mi"

        /**
         * The Go runtime's soft limit, three quarters of [MEMORY_LIMIT]: the collector collects
         * garbage harder as a full queue nears it, instead of letting the heap double before a cycle.
         */
        const val GO_MEM_LIMIT = "3GiB"

        /** Volume carrying the node's root filesystem into the collector container. */
        const val HOST_ROOT_VOLUME = "host-root"

        /**
         * Where [HOST_ROOT_VOLUME] is mounted. Must match `root_path` in
         * `otel-collector-config.yaml`, or the host_metrics scrapers describe the container instead
         * of the node.
         */
        const val HOST_ROOT_MOUNT_PATH = "/hostfs"

        /** In-cluster export endpoints used in local mode: Mimir's remote write and Loki's OTLP base. */
        private val LOCAL_METRICS_ENDPOINT =
            "http://${Constants.K8s.MIMIR_APP_LABEL}.default.svc.cluster.local:${Constants.K8s.MIMIR_HTTP_PORT}/api/v1/push"
        private val LOCAL_LOGS_ENDPOINT =
            "http://${Constants.K8s.LOKI_APP_LABEL}.default.svc.cluster.local:${Constants.K8s.LOKI_HTTP_PORT}/otlp"
        private val LOCAL_TEMPO_ENDPOINT =
            "tempo.default.svc.cluster.local:${Constants.K8s.TEMPO_OTLP_GRPC_PORT}"
    }

    /**
     * Reads the metrics registry — all ConfigMaps labeled `easydblab.com/workload-metrics=true` —
     * and returns one [WorkloadScrapeConfig] per running workload.
     */
    fun listWorkloadScrapeConfigs(client: KubernetesClient): List<WorkloadScrapeConfig> {
        val configMaps =
            client
                .configMaps()
                .inAnyNamespace()
                .withLabel(WORKLOAD_METRICS_LABEL, "true")
                .list()
                .items
        log.debug { "Found ${configMaps.size} workload metrics ConfigMaps" }
        return configMaps.mapNotNull { cm ->
            val data = cm.data ?: return@mapNotNull null
            val jobName = data["job-name"] ?: return@mapNotNull null
            val port = data["port"]?.toIntOrNull() ?: return@mapNotNull null
            val path = data["path"] ?: "/metrics"
            val username = data["username"] ?: ""
            val podSelector = data["pod-selector"] ?: ""
            // Falls back to jobName for ConfigMaps written before the kit-name key was added
            val kitName = data["kit-name"] ?: jobName
            WorkloadScrapeConfig(
                kitName = kitName,
                jobName = jobName,
                port = port,
                path = path,
                username = username,
                podSelector = podSelector,
            )
        }
    }

    /**
     * Builds all OTel Collector K8s resources in apply order.
     *
     * @param scrapeConfigs Dynamic per-workload scrape targets from the metrics registry.
     *   Pass the result of [listWorkloadScrapeConfigs] to include currently-running workloads.
     * @param telemetryRedirect When non-null, the collector exports to this external stack's
     *   endpoints instead of the in-cluster backends.
     * @param cni The cluster's pod-network datapath. Cilium adds the agent, operator, and Hubble
     *   scrape jobs; Flannel renders none of them.
     * @return List of: ServiceAccount, ClusterRole, ClusterRoleBinding, ConfigMap, DaemonSet, Service
     */
    fun buildAllResources(
        scrapeConfigs: List<WorkloadScrapeConfig> = emptyList(),
        telemetryRedirect: TelemetryRedirect? = null,
        cni: CniMode = CniMode.Flannel,
    ): List<HasMetadata> =
        listOf(
            buildServiceAccount(),
            buildClusterRole(),
            buildClusterRoleBinding(),
            buildConfigMap(scrapeConfigs, telemetryRedirect, cni),
            buildDaemonSet(),
            buildService(),
        )

    /**
     * Builds the ServiceAccount for OTel Collector pods.
     * Required by the k8s_attributes processor for K8s API access.
     */
    fun buildServiceAccount(): ServiceAccount =
        ServiceAccountBuilder()
            .withNewMetadata()
            .withName(SERVICE_ACCOUNT_NAME)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", APP_LABEL)
            .endMetadata()
            .build()

    /**
     * Builds the ClusterRole granting read access to pods and nodes.
     * Required by the k8s_attributes processor to extract node labels as resource attributes.
     */
    fun buildClusterRole(): ClusterRole =
        ClusterRoleBuilder()
            .withNewMetadata()
            .withName(CLUSTER_ROLE_NAME)
            .addToLabels("app.kubernetes.io/name", APP_LABEL)
            .endMetadata()
            .addNewRule()
            .withApiGroups("")
            .withResources("pods", "nodes")
            .withVerbs("get", "watch", "list")
            .endRule()
            .build()

    /**
     * Builds the ClusterRoleBinding linking the ServiceAccount to the ClusterRole.
     */
    fun buildClusterRoleBinding(): ClusterRoleBinding =
        ClusterRoleBindingBuilder()
            .withNewMetadata()
            .withName(CLUSTER_ROLE_NAME)
            .addToLabels("app.kubernetes.io/name", APP_LABEL)
            .endMetadata()
            .withNewRoleRef()
            .withApiGroup("rbac.authorization.k8s.io")
            .withKind("ClusterRole")
            .withName(CLUSTER_ROLE_NAME)
            .endRoleRef()
            .addNewSubject()
            .withKind("ServiceAccount")
            .withName(SERVICE_ACCOUNT_NAME)
            .withNamespace(NAMESPACE)
            .endSubject()
            .build()

    /**
     * Builds the OTel Collector ConfigMap, merging static infrastructure scrape jobs
     * with dynamic per-workload scrape jobs from the metrics registry.
     *
     * @param scrapeConfigs Workload scrape targets to inject (from [listWorkloadScrapeConfigs])
     * @param telemetryRedirect When non-null, the three export endpoints resolve to this external
     *   stack; when null they resolve to the in-cluster service addresses (local mode, unchanged).
     * @param cni The cluster's pod-network datapath; only Cilium renders the CNI scrape jobs.
     */
    fun buildConfigMap(
        scrapeConfigs: List<WorkloadScrapeConfig> = emptyList(),
        telemetryRedirect: TelemetryRedirect? = null,
        cni: CniMode = CniMode.Flannel,
    ): ConfigMap =
        ConfigMapBuilder()
            .withNewMetadata()
            .withName(CONFIGMAP_NAME)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", APP_LABEL)
            .endMetadata()
            .addToData(
                CONFIG_DATA_KEY,
                templateService
                    .fromResource(
                        OtelManifestBuilder::class.java,
                        "otel-collector-config.yaml",
                    ).substitute(
                        mapOf(
                            "KIT_SCRAPE_JOBS" to renderScrapeJobs(buildDynamicScrapeJobs(scrapeConfigs)),
                            "INFRA_SCRAPE_JOBS" to
                                renderScrapeJobs(buildLocalBackendScrapeJobs(telemetryRedirect) + buildInfraScrapeJobs(cni)),
                            "METRICS_ENDPOINT" to (telemetryRedirect?.metrics ?: LOCAL_METRICS_ENDPOINT),
                            "LOGS_ENDPOINT" to (telemetryRedirect?.logs ?: LOCAL_LOGS_ENDPOINT),
                            "TEMPO_ENDPOINT" to (telemetryRedirect?.traces ?: LOCAL_TEMPO_ENDPOINT),
                        ),
                    ),
            ).build()

    private fun buildDynamicScrapeJobs(configs: List<WorkloadScrapeConfig>): List<PrometheusScrapeJob> =
        configs.map { config ->
            if (config.podSelector.isNotBlank()) buildPodScrapeJob(config) else buildStaticScrapeJob(config)
        }

    /**
     * The infrastructure scrape jobs that carry Prometheus meta-labels in their relabel rules and
     * so cannot live in the YAML template (a bare `__x__` there is a template placeholder):
     * kube-state-metrics and the K3s embedded etcd on every cluster, plus the CNI jobs from [buildCniScrapeJobs].
     */
    fun buildInfraScrapeJobs(cni: CniMode): List<PrometheusScrapeJob> =
        listOf(buildKubeStateMetricsScrapeJob(), buildEtcdScrapeJob()) + buildCniScrapeJobs(cni)

    /**
     * The scrape jobs for the local telemetry backends' own metrics: Mimir, Loki, Tempo and the
     * Pyroscope server, so rejected writes, dropped samples and failed flushes are queryable.
     * Each is one pod on the control node, while the collector runs on every node, so a static
     * `localhost` target would leave every other node's collector reporting the job down for the
     * life of the cluster. Like kube-state-metrics, each is found by node-local pod discovery
     * (label `app.kubernetes.io/name`, its metrics port), so only the collector on the pod's node
     * scrapes it; `instance` is the pod name. A redirect cluster deploys neither, so it renders none
     * of them.
     */
    fun buildLocalBackendScrapeJobs(telemetryRedirect: TelemetryRedirect?): List<PrometheusScrapeJob> =
        when (telemetryRedirect) {
            null ->
                listOf(
                    buildLocalBackendScrapeJob(Constants.K8s.MIMIR_APP_LABEL, Constants.K8s.MIMIR_HTTP_PORT),
                    buildLocalBackendScrapeJob(Constants.K8s.LOKI_APP_LABEL, Constants.K8s.LOKI_HTTP_PORT),
                    buildLocalBackendScrapeJob(Constants.K8s.TEMPO_APP_LABEL, Constants.K8s.TEMPO_PORT),
                    buildLocalBackendScrapeJob(Constants.K8s.PYROSCOPE_APP_LABEL, Constants.K8s.PYROSCOPE_PORT),
                )
            else -> emptyList()
        }

    /** A local backend whose job name is also its pod's `app.kubernetes.io/name` label value. */
    private fun buildLocalBackendScrapeJob(
        name: String,
        port: Int,
    ) = buildNodeLocalPodScrapeJob(
        jobName = name,
        namespace = NAMESPACE,
        podLabel = "app.kubernetes.io/name",
        podLabelValue = name,
        port = port,
    )

    /**
     * kube-state-metrics runs as ONE pod on the control node, in the pod network. Every collector
     * in the DaemonSet could reach it through its ClusterIP Service, but then every node would
     * scrape the same series under its own `instance`. Pod discovery filtered to the collector's
     * own node means exactly one collector scrapes it; `instance` is the pod name.
     */
    private fun buildKubeStateMetricsScrapeJob() =
        buildNodeLocalPodScrapeJob(
            jobName = Constants.KubeStateMetrics.NAME,
            namespace = NAMESPACE,
            podLabel = "app.kubernetes.io/name",
            podLabelValue = Constants.KubeStateMetrics.NAME,
            port = Constants.KubeStateMetrics.METRICS_PORT,
        )

    /**
     * The K3s server's embedded etcd, whose metrics listener is on `localhost:2381` of the
     * control node (`etcd-expose-metrics` in the datastore drop-in). The collector is a DaemonSet,
     * so a static `localhost` target would leave every other node's collector reporting the job
     * down for the life of the cluster. Node discovery keeps only the collector's own node, and
     * only when K3s labelled it an etcd node (`node-role.kubernetes.io/etcd=true`), so the
     * control node's collector alone scrapes it. `instance` carries the node name and the port,
     * like the other node-local jobs.
     */
    private fun buildEtcdScrapeJob() =
        PrometheusScrapeJob(
            jobName = Constants.K3s.ETCD_JOB_NAME,
            scrapeInterval = SCRAPE_INTERVAL,
            kubernetesSdConfigs = listOf(PrometheusKubernetesSdConfig(role = "node")),
            metricsPath = "/metrics",
            relabelConfigs =
                listOf(
                    PrometheusRelabelConfig(
                        sourceLabels = listOf("__meta_kubernetes_node_label_node_role_kubernetes_io_etcd"),
                        regex = "true",
                        action = "keep",
                    ),
                    PrometheusRelabelConfig(
                        sourceLabels = listOf("__meta_kubernetes_node_name"),
                        regex = "\${env:HOSTNAME}",
                        action = "keep",
                    ),
                    PrometheusRelabelConfig(
                        targetLabel = "__address__",
                        replacement = "localhost:${Constants.K3s.ETCD_METRICS_PORT}",
                    ),
                    PrometheusRelabelConfig(
                        targetLabel = "instance",
                        replacement = "\${env:HOSTNAME}:${Constants.K3s.ETCD_METRICS_PORT}",
                    ),
                    PrometheusRelabelConfig(targetLabel = "cluster", replacement = "\${env:CLUSTER_NAME}"),
                ),
        )

    /**
     * The scrape jobs that exist only when the cluster's CNI is Cilium. Flannel has no agent,
     * operator, or Hubble endpoint, so rendering these there would have every collector poll
     * three ports nothing listens on for the life of the cluster.
     *
     * The agent and Hubble are per-node hostNetwork endpoints, scraped at `localhost` by the
     * collector on the same node. The operator runs on exactly one node, so it is found by pod
     * discovery in `kube-system` (label `io.cilium/app=operator`, its metrics port) and, like every
     * pod-SD job here, only by the collector on that node.
     */
    fun buildCniScrapeJobs(cni: CniMode): List<PrometheusScrapeJob> =
        when (cni) {
            CniMode.Flannel -> emptyList()
            CniMode.Cilium ->
                listOf(
                    buildLocalhostScrapeJob("cilium-agent", Constants.Cilium.AGENT_METRICS_PORT),
                    buildLocalhostScrapeJob("hubble", Constants.Cilium.HUBBLE_METRICS_PORT),
                    buildCiliumOperatorScrapeJob(),
                )
        }

    private fun buildLocalhostScrapeJob(
        jobName: String,
        port: Int,
    ) = PrometheusScrapeJob(
        jobName = jobName,
        scrapeInterval = SCRAPE_INTERVAL,
        staticConfigs = listOf(PrometheusStaticConfig(targets = listOf("localhost:$port"))),
        metricsPath = "/metrics",
        relabelConfigs =
            listOf(
                PrometheusRelabelConfig(targetLabel = "instance", replacement = "\${env:HOSTNAME}:$port"),
                PrometheusRelabelConfig(targetLabel = "cluster", replacement = "\${env:CLUSTER_NAME}"),
            ),
    )

    private fun buildCiliumOperatorScrapeJob() =
        buildNodeLocalPodScrapeJob(
            jobName = "cilium-operator",
            namespace = Constants.Cilium.NAMESPACE,
            podLabel = Constants.Cilium.OPERATOR_POD_LABEL,
            podLabelValue = Constants.Cilium.OPERATOR_POD_LABEL_VALUE,
            port = Constants.Cilium.OPERATOR_METRICS_PORT,
        )

    /**
     * A pod-discovery job for a singleton pod selected by one label, scraped only by the collector
     * on the pod's own node so one series set exists. Pod SD yields one target per declared
     * container port, so the job keeps only [port] and then addresses the pod IP on it directly;
     * `instance` is the pod name.
     */
    private fun buildNodeLocalPodScrapeJob(
        jobName: String,
        namespace: String,
        podLabel: String,
        podLabelValue: String,
        port: Int,
    ) = PrometheusScrapeJob(
        jobName = jobName,
        scrapeInterval = SCRAPE_INTERVAL,
        kubernetesSdConfigs =
            listOf(
                PrometheusKubernetesSdConfig(
                    role = "pod",
                    namespaces = PrometheusSdNamespaces(names = listOf(namespace)),
                ),
            ),
        metricsPath = "/metrics",
        relabelConfigs =
            listOf(
                PrometheusRelabelConfig(
                    sourceLabels = listOf(podLabelMetaKey(podLabel)),
                    regex = podLabelValue,
                    action = "keep",
                ),
                PrometheusRelabelConfig(
                    sourceLabels = listOf("__meta_kubernetes_pod_node_name"),
                    regex = "\${env:HOSTNAME}",
                    action = "keep",
                ),
                PrometheusRelabelConfig(
                    sourceLabels = listOf("__meta_kubernetes_pod_container_port_number"),
                    regex = port.toString(),
                    action = "keep",
                ),
                // OTel expands $$ to a literal $, leaving Prometheus its $1 capture group.
                PrometheusRelabelConfig(
                    sourceLabels = listOf("__meta_kubernetes_pod_ip"),
                    targetLabel = "__address__",
                    replacement = "\$\$1:$port",
                ),
                PrometheusRelabelConfig(
                    sourceLabels = listOf("__meta_kubernetes_pod_name"),
                    targetLabel = "instance",
                ),
                PrometheusRelabelConfig(targetLabel = "cluster", replacement = "\${env:CLUSTER_NAME}"),
            ),
    )

    private fun renderScrapeJobs(jobs: List<PrometheusScrapeJob>): String {
        if (jobs.isEmpty()) return ""
        // 8-space indent matches the depth of `- job_name:` entries under
        // `receivers.prometheus.config.scrape_configs` in otel-collector-config.yaml.
        // If the scrape_configs indentation changes, this must change too.
        return Yaml()
            .encodeToString(ListSerializer(PrometheusScrapeJob.serializer()), jobs)
            .trimEnd()
            .lines()
            .joinToString("\n") { line -> if (line.isEmpty()) "" else "        $line" }
    }

    /**
     * Builds a static NodePort scrape job. Every collector on every node scrapes the same
     * `localhost:<nodePort>` target, so `instance` is stamped with the collector's own hostname.
     */
    private fun buildStaticScrapeJob(config: WorkloadScrapeConfig) =
        PrometheusScrapeJob(
            // Use kitName-jobName compound key to ensure uniqueness in all cases:
            // - Same kit with multiple scrape targets (e.g. kafka-exporter and kafka-jmx)
            // - Multiple kit instances sharing the same jobName (e.g. postgres-duckdb and postgres-postgis)
            jobName = "${config.kitName}-${config.jobName}",
            scrapeInterval = SCRAPE_INTERVAL,
            staticConfigs = listOf(PrometheusStaticConfig(targets = listOf("localhost:${config.port}"))),
            metricsPath = config.path,
            relabelConfigs =
                listOf(
                    // Preserve the logical job name from kit.yaml as the `job` label so
                    // Prometheus queries like job="postgres" continue to work across instances.
                    PrometheusRelabelConfig(targetLabel = "job", replacement = config.jobName),
                    PrometheusRelabelConfig(targetLabel = "instance", replacement = "\${env:HOSTNAME}:${config.port}"),
                    PrometheusRelabelConfig(targetLabel = "cluster", replacement = "\${env:CLUSTER_NAME}"),
                ),
            basicAuth = if (config.username.isNotBlank()) PrometheusBasicAuth(username = config.username) else null,
        )

    /**
     * Builds a pod service-discovery scrape job. Each pod is scraped directly on its own IP, so
     * `instance` carries the pod name (e.g. `tidb-tikv-0`) — the stable per-store identity a shared
     * NodePort cannot provide. Discovery is filtered to pods matching [WorkloadScrapeConfig.podSelector]
     * that are co-located on the scraping collector's node (`__meta_kubernetes_pod_node_name` == the
     * collector's `HOSTNAME`). Node-local filtering is essential: without it, every collector in the
     * DaemonSet would scrape every pod, producing duplicate series for the same `instance`.
     */
    private fun buildPodScrapeJob(config: WorkloadScrapeConfig): PrometheusScrapeJob {
        val selectorRelabels =
            config.podSelector
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { pair ->
                    val (key, value) = pair.split("=", limit = 2).let { it[0].trim() to it.getOrElse(1) { "" }.trim() }
                    PrometheusRelabelConfig(
                        sourceLabels = listOf(podLabelMetaKey(key)),
                        regex = value,
                        action = "keep",
                    )
                }
        return PrometheusScrapeJob(
            jobName = "${config.kitName}-${config.jobName}",
            scrapeInterval = SCRAPE_INTERVAL,
            kubernetesSdConfigs =
                listOf(
                    PrometheusKubernetesSdConfig(
                        role = "pod",
                        namespaces = PrometheusSdNamespaces(names = listOf(NAMESPACE)),
                    ),
                ),
            metricsPath = config.path,
            relabelConfigs =
                selectorRelabels +
                    listOf(
                        // Only scrape pods on this collector's node — one TiKV pod per db node.
                        PrometheusRelabelConfig(
                            sourceLabels = listOf("__meta_kubernetes_pod_node_name"),
                            regex = "\${env:HOSTNAME}",
                            action = "keep",
                        ),
                        // Target the pod IP directly on its container metrics port (not the NodePort).
                        // OTel expands $$ to a literal $, leaving Prometheus its $1 capture group.
                        PrometheusRelabelConfig(
                            sourceLabels = listOf("__meta_kubernetes_pod_ip"),
                            targetLabel = "__address__",
                            replacement = "\$\$1:${config.port}",
                        ),
                        // Per-pod identity: instance = pod name (the store), not the NodePort.
                        PrometheusRelabelConfig(
                            sourceLabels = listOf("__meta_kubernetes_pod_name"),
                            targetLabel = "instance",
                        ),
                        PrometheusRelabelConfig(targetLabel = "job", replacement = config.jobName),
                        PrometheusRelabelConfig(targetLabel = "cluster", replacement = "\${env:CLUSTER_NAME}"),
                    ),
            basicAuth = if (config.username.isNotBlank()) PrometheusBasicAuth(username = config.username) else null,
        )
    }

    /**
     * Converts a K8s pod label key (e.g. `app.kubernetes.io/component`) into the Prometheus
     * pod-discovery meta-label (`__meta_kubernetes_pod_label_app_kubernetes_io_component`).
     * Prometheus sanitizes label names by replacing every non-alphanumeric character with `_`.
     */
    private fun podLabelMetaKey(key: String): String {
        val sanitized = key.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("")
        return "__meta_kubernetes_pod_label_$sanitized"
    }

    /**
     * Builds the OTel Collector DaemonSet.
     *
     * Runs on all nodes with hostNetwork, privileged mode.
     * Mounts log directories as hostPath volumes for system, Cassandra,
     * and K8s container log collection. `/mnt/db1/container-logs` is mounted so the
     * collector can follow the `/var/log/pods` symlink when logs are on NVMe storage.
     * ClickHouse logs via container stdout — no host path mount needed.
     */
    @Suppress("LongMethod")
    fun buildDaemonSet(): DaemonSet =
        DaemonSetBuilder()
            .withNewMetadata()
            .withName(APP_LABEL)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", APP_LABEL)
            .endMetadata()
            .withNewSpec()
            .withNewSelector()
            .addToMatchLabels("app.kubernetes.io/name", APP_LABEL)
            .endSelector()
            .withNewTemplate()
            .withNewMetadata()
            .addToLabels("app.kubernetes.io/name", APP_LABEL)
            .endMetadata()
            .withNewSpec()
            .withServiceAccountName(SERVICE_ACCOUNT_NAME)
            .hostNetworked()
            .addNewToleration()
            .withOperator("Exists")
            .endToleration()
            .addNewContainer()
            .withName(APP_LABEL)
            .withImage(IMAGE)
            .withSecurityContext(
                SecurityContextBuilder()
                    .withPrivileged(true)
                    .withRunAsUser(0L)
                    .withRunAsGroup(0L)
                    .build(),
            ).withArgs("--config=/etc/otel-collector-config.yaml")
            .withNewResources()
            .addToRequests("memory", Quantity(MEMORY_REQUEST))
            .addToLimits("memory", Quantity(MEMORY_LIMIT))
            .endResources()
            .addNewEnv()
            .withName("GOMEMLIMIT")
            .withValue(GO_MEM_LIMIT)
            .endEnv()
            .addNewPort()
            .withContainerPort(Constants.K8s.OTEL_GRPC_PORT)
            .withHostPort(Constants.K8s.OTEL_GRPC_PORT)
            .withProtocol("TCP")
            .withName("otlp-grpc")
            .endPort()
            .addNewPort()
            .withContainerPort(Constants.K8s.OTEL_HTTP_PORT)
            .withHostPort(Constants.K8s.OTEL_HTTP_PORT)
            .withProtocol("TCP")
            .withName("otlp-http")
            .endPort()
            .addNewPort()
            .withContainerPort(Constants.K8s.OTEL_HEALTH_PORT)
            .withHostPort(Constants.K8s.OTEL_HEALTH_PORT)
            .withProtocol("TCP")
            .withName("health")
            .endPort()
            .addNewPort()
            .withContainerPort(Constants.K8s.JAEGER_THRIFT_COMPACT_PORT)
            .withHostPort(Constants.K8s.JAEGER_THRIFT_COMPACT_PORT)
            .withProtocol("UDP")
            .withName("jaeger-compact")
            .endPort()
            .addNewEnv()
            .withName("HOSTNAME")
            .withNewValueFrom()
            .withNewFieldRef()
            .withFieldPath("spec.nodeName")
            .endFieldRef()
            .endValueFrom()
            .endEnv()
            .addNewEnv()
            .withName("CLUSTER_NAME")
            .withNewValueFrom()
            .withNewConfigMapKeyRef()
            .withName("cluster-config")
            .withKey("cluster_name")
            .endConfigMapKeyRef()
            .endValueFrom()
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
            .addToVolumeMounts(
                VolumeMountBuilder()
                    .withName("config")
                    .withMountPath("/etc/otel-collector-config.yaml")
                    .withSubPath(CONFIG_DATA_KEY)
                    .withReadOnly(true)
                    .build(),
                VolumeMountBuilder()
                    .withName("var-log")
                    .withMountPath("/var/log")
                    .withReadOnly(true)
                    .build(),
                VolumeMountBuilder()
                    .withName("container-logs")
                    .withMountPath("/mnt/db1/container-logs")
                    .withReadOnly(true)
                    .build(),
                VolumeMountBuilder()
                    .withName("cassandra-logs")
                    .withMountPath("/mnt/db1/cassandra/logs")
                    .withReadOnly(true)
                    .build(),
                // The host root, for the host_metrics receiver's root_path. Without it the
                // filesystem scraper enumerates the container's own mounts and finds nothing worth
                // reporting, which is why every filesystem panel was empty. Read-only: nothing here
                // writes to the node.
                VolumeMountBuilder()
                    .withName(HOST_ROOT_VOLUME)
                    .withMountPath(HOST_ROOT_MOUNT_PATH)
                    .withReadOnly(true)
                    .build(),
            ).withNewLivenessProbe()
            .withNewHttpGet()
            .withPath("/")
            .withNewPort(Constants.K8s.OTEL_HEALTH_PORT)
            .endHttpGet()
            .withInitialDelaySeconds(LIVENESS_INITIAL_DELAY)
            .withPeriodSeconds(LIVENESS_PERIOD)
            .endLivenessProbe()
            .withNewReadinessProbe()
            .withNewHttpGet()
            .withPath("/")
            .withNewPort(Constants.K8s.OTEL_HEALTH_PORT)
            .endHttpGet()
            .withInitialDelaySeconds(READINESS_INITIAL_DELAY)
            .withPeriodSeconds(READINESS_PERIOD)
            .endReadinessProbe()
            .endContainer()
            .addNewVolume()
            .withName("config")
            .withConfigMap(
                ConfigMapVolumeSourceBuilder()
                    .withName(CONFIGMAP_NAME)
                    .build(),
            ).endVolume()
            .addNewVolume()
            .withName("var-log")
            .withHostPath(
                HostPathVolumeSourceBuilder()
                    .withPath("/var/log")
                    .withType("DirectoryOrCreate")
                    .build(),
            ).endVolume()
            .addNewVolume()
            .withName("container-logs")
            .withHostPath(
                HostPathVolumeSourceBuilder()
                    .withPath("/mnt/db1/container-logs")
                    .withType("DirectoryOrCreate")
                    .build(),
            ).endVolume()
            .addNewVolume()
            .withName(HOST_ROOT_VOLUME)
            .withHostPath(
                HostPathVolumeSourceBuilder()
                    .withPath("/")
                    .withType("Directory")
                    .build(),
            ).endVolume()
            .addNewVolume()
            .withName("cassandra-logs")
            .withHostPath(
                HostPathVolumeSourceBuilder()
                    .withPath("/mnt/db1/cassandra/logs")
                    .withType("DirectoryOrCreate")
                    .build(),
            ).endVolume()
            .endSpec()
            .endTemplate()
            .endSpec()
            .build()

    /**
     * Builds a ClusterIP Service exposing the OTLP gRPC port (4317) for in-cluster access.
     *
     * Allows standard K8s pods (non-hostNetwork, e.g. TiDB Operator-managed pods) to push
     * traces to `otel-collector.default.svc.cluster.local:4317` without knowing node IPs.
     */
    fun buildService(): Service =
        ServiceBuilder()
            .withNewMetadata()
            .withName(APP_LABEL)
            .withNamespace(NAMESPACE)
            .addToLabels("app.kubernetes.io/name", APP_LABEL)
            .endMetadata()
            .withNewSpec()
            .withType("ClusterIP")
            .addToSelector("app.kubernetes.io/name", APP_LABEL)
            .addNewPort()
            .withName("otlp-grpc")
            .withPort(Constants.K8s.OTEL_GRPC_PORT)
            .withProtocol("TCP")
            .endPort()
            .addNewPort()
            .withName("jaeger-compact")
            .withPort(Constants.K8s.JAEGER_THRIFT_COMPACT_PORT)
            .withProtocol("UDP")
            .endPort()
            .endSpec()
            .build()
}
