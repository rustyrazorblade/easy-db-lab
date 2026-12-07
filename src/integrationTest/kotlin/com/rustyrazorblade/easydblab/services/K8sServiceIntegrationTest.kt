package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.SharedK3s
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.WorkspaceK8s
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.beyla.BeylaManifestBuilder
import com.rustyrazorblade.easydblab.configuration.compactor.CompactorAgentJar
import com.rustyrazorblade.easydblab.configuration.compactor.CompactorManifestBuilder
import com.rustyrazorblade.easydblab.configuration.compactor.Scratch
import com.rustyrazorblade.easydblab.configuration.ebpfexporter.EbpfExporterManifestBuilder
import com.rustyrazorblade.easydblab.configuration.grafana.DocumentsBucket
import com.rustyrazorblade.easydblab.configuration.grafana.GrafanaManifestBuilder
import com.rustyrazorblade.easydblab.configuration.kubestatemetrics.KubeStateMetricsManifestBuilder
import com.rustyrazorblade.easydblab.configuration.loki.LokiManifestBuilder
import com.rustyrazorblade.easydblab.configuration.mimir.MimirManifestBuilder
import com.rustyrazorblade.easydblab.configuration.otel.JournaldOtelManifestBuilder
import com.rustyrazorblade.easydblab.configuration.otel.OtelManifestBuilder
import com.rustyrazorblade.easydblab.configuration.pyroscope.PyroscopeManifestBuilder
import com.rustyrazorblade.easydblab.configuration.registry.RegistryManifestBuilder
import com.rustyrazorblade.easydblab.configuration.s3manager.S3ManagerManifestBuilder
import com.rustyrazorblade.easydblab.configuration.tempo.TempoManifestBuilder
import com.rustyrazorblade.easydblab.configuration.yace.YaceManifestBuilder
import com.rustyrazorblade.easydblab.events.EventBus
import io.fabric8.kubernetes.api.model.ConfigMapBuilder
import io.fabric8.kubernetes.api.model.PersistentVolumeBuilder
import io.fabric8.kubernetes.api.model.Quantity
import io.fabric8.kubernetes.client.Config
import io.fabric8.kubernetes.client.KubernetesClientBuilder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.slf4j.LoggerFactory
import org.testcontainers.containers.output.Slf4jLogConsumer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.k3s.K3sContainer

/**
 * Integration tests for K8s manifest application using TestContainers with K3s.
 *
 * These tests verify that all Fabric8-built resources can be applied successfully
 * to a real K3s cluster and that pods actually get scheduled and start running.
 * The cluster helpers they use are in [K8sClusterTestBase].
 *
 * Note: All resources are deployed to the 'default' namespace.
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class K8sServiceIntegrationTest : K8sClusterTestBase() {
    companion object {
        @Container
        @JvmStatic
        val k3s: K3sContainer =
            SharedK3s.newContainer().withLogConsumer(Slf4jLogConsumer(LoggerFactory.getLogger("k3s"))) as K3sContainer
    }

    private lateinit var templateService: TemplateService

    @BeforeAll
    fun setup() {
        val kubeconfig = k3s.kubeConfigYaml
        val config = Config.fromKubeconfig(kubeconfig)
        client =
            KubernetesClientBuilder()
                .withConfig(config)
                .build()

        val mockClusterStateManager = mock<ClusterStateManager>()
        whenever(mockClusterStateManager.load()).thenReturn(
            ClusterState(name = "test"),
        )
        templateService = TemplateService(mockClusterStateManager, TestProfiles.awsAccessOf(TestProfiles.profile(keyName = "")))

        val clusterConfig =
            ConfigMapBuilder()
                .withNewMetadata()
                .withName("cluster-config")
                .withNamespace(DEFAULT_NAMESPACE)
                .endMetadata()
                .addToData("control_node_ip", "10.0.0.1")
                .addToData("aws_region", "us-west-2")
                .addToData("s3_bucket", "test-bucket")
                .addToData("traces_s3_prefix", "tempo")
                .addToData("cluster_name", "test")
                .build()
        client.resource(clusterConfig).forceConflicts().serverSideApply()

        val datasources =
            ConfigMapBuilder()
                .withNewMetadata()
                .withName("grafana-datasources")
                .withNamespace(DEFAULT_NAMESPACE)
                .addToLabels("app.kubernetes.io/name", "grafana")
                .endMetadata()
                .addToData(
                    "datasources.yaml",
                    """
                    apiVersion: 1
                    datasources:
                      - name: VictoriaMetrics
                        type: prometheus
                        url: http://localhost:8428
                        access: proxy
                        isDefault: true
                    """.trimIndent(),
                ).build()
        client.resource(datasources).forceConflicts().serverSideApply()
    }

    // -----------------------------------------------------------------------
    // Phase 1: Set up prerequisites that pods need to start
    // -----------------------------------------------------------------------

    @Test
    @Order(3)
    fun `label node and create host directories needed by pods`() {
        // Label the K3s node as a db node so ClickHouse pods can schedule
        val nodeName =
            client
                .nodes()
                .list()
                .items
                .first()
                .metadata
                .name
        labelNode(nodeName, mapOf("type" to "db", Constants.NODE_ORDINAL_LABEL to "0"))

        // Registry needs /opt/registry/certs with TLS cert and key (hostPath type: Directory)
        k3s.execInContainer("mkdir", "-p", "/opt/registry/certs")
        k3s.execInContainer(
            "sh",
            "-c",
            "openssl req -x509 -newkey rsa:2048 -keyout /opt/registry/certs/registry.key " +
                "-out /opt/registry/certs/registry.crt -days 1 -nodes -subj '/CN=registry'",
        )

        // Data directories for Victoria (images run as non-root, need write access)
        k3s.execInContainer("mkdir", "-p", "/mnt/db1/victoriametrics")
        k3s.execInContainer("chmod", "777", "/mnt/db1/victoriametrics")
        k3s.execInContainer("mkdir", "-p", "/mnt/db1/victorialogs")
        k3s.execInContainer("chmod", "777", "/mnt/db1/victorialogs")

        // Database log directory for OTel
        k3s.execInContainer("mkdir", "-p", "/mnt/db1")
    }

    // -----------------------------------------------------------------------
    // Phase 2: Apply all resources (same as before, but prerequisites are met)
    // -----------------------------------------------------------------------

    @Test
    @Order(10)
    fun `should apply OTel Collector resources`() {
        val resources = OtelManifestBuilder(templateService).buildAllResources()
        applyAndVerify(resources)

        assertServiceAccountExists("otel-collector")
        assertClusterRoleExists("otel-collector")
        assertClusterRoleBindingExists("otel-collector")
        assertConfigMapExists("otel-collector-config", "otel-collector-config.yaml")
        assertDaemonSetExists("otel-collector")
        assertServiceExists("otel-collector")
    }

    @Test
    @Order(14)
    fun `should apply OTel Journald resources`() {
        val resources = JournaldOtelManifestBuilder(templateService).buildAllResources()
        applyAndVerify(resources)

        assertConfigMapExists("fluent-bit-journald-config", "fluent-bit-journald.yaml")
        assertDaemonSetExists("fluent-bit-journald")
    }

    @Test
    @Order(11)
    fun `should apply ebpf_exporter resources`() {
        val resources = EbpfExporterManifestBuilder().buildAllResources()
        applyAndVerify(resources)

        assertDaemonSetExists("ebpf-exporter")
    }

    @Test
    @Order(12)
    fun `should apply Mimir and Loki resources`() {
        applyAndVerify(MimirManifestBuilder(templateService).buildAllResources())
        applyAndVerify(LokiManifestBuilder(templateService).buildAllResources())

        assertConfigMapExists("mimir-config", MimirManifestBuilder.CONFIG_FILE)
        assertServiceExists("mimir")
        assertDeploymentExists("mimir")
        assertConfigMapExists("loki-config", LokiManifestBuilder.CONFIG_FILE)
        assertServiceExists("loki")
        assertDeploymentExists("loki")
    }

    @Test
    @Order(13)
    fun `should apply Tempo resources`() {
        val resources = TempoManifestBuilder(templateService).buildAllResources()
        applyAndVerify(resources)

        assertConfigMapExists("tempo-config", "tempo.yaml")
        assertServiceExists("tempo")
        assertDeploymentExists("tempo")
    }

    @Test
    @Order(15)
    fun `should apply Registry resources`() {
        val resources = RegistryManifestBuilder().buildAllResources()
        applyAndVerify(resources)

        assertDeploymentExists("registry")
    }

    @Test
    @Order(16)
    fun `should apply S3 Manager resources`() {
        val resources = S3ManagerManifestBuilder(templateService).buildAllResources()
        applyAndVerify(resources)

        assertDeploymentExists("s3manager")
    }

    @Test
    @Order(17)
    fun `should apply Beyla resources`() {
        val resources = BeylaManifestBuilder(templateService).buildAllResources()
        applyAndVerify(resources)

        assertConfigMapExists("beyla-config", "beyla-config.yaml")
        assertDaemonSetExists("beyla")
    }

    @Test
    @Order(18)
    fun `should apply Pyroscope resources`() {
        val resources = PyroscopeManifestBuilder(templateService).buildAllResources()
        applyAndVerify(resources)

        assertConfigMapExists("pyroscope-config", "config.yaml")
        assertServiceExists("pyroscope")
        assertDeploymentExists("pyroscope")
        assertServiceAccountExists("pyroscope-ebpf")
        assertClusterRoleExists("pyroscope-ebpf")
        assertClusterRoleBindingExists("pyroscope-ebpf")
        assertConfigMapExists("pyroscope-ebpf-config", "config.alloy")
        assertDaemonSetExists("pyroscope-ebpf")
    }

    @Test
    @Order(19)
    fun `should apply YACE resources`() {
        val resources = YaceManifestBuilder(templateService).buildAllResources()
        applyAndVerify(resources)

        assertConfigMapExists("yace-config", "yace-config.yaml")
        assertDeploymentExists("yace")
    }

    @Test
    @Order(20)
    fun `should apply kube-state-metrics resources`() {
        val resources = KubeStateMetricsManifestBuilder().buildAllResources()
        applyAndVerify(resources)

        assertServiceAccountExists("kube-state-metrics")
        assertClusterRoleExists("kube-state-metrics")
        assertClusterRoleBindingExists("kube-state-metrics")
        assertServiceExists("kube-state-metrics")
        assertDeploymentExists("kube-state-metrics")
    }

    @Test
    @Order(21)
    fun `should apply Grafana resources`() {
        val builder = GrafanaManifestBuilder(templateService)

        // Apply provisioning ConfigMap
        applyAndVerify(listOf(builder.buildDashboardProvisioningConfigMap()))
        assertConfigMapExists("grafana-dashboards-config", "dashboards.yaml")

        // Apply all resources including Deployment. Dashboards are files on the hostPath, not
        // K8s objects, so nothing per dashboard is expected here.
        applyAndVerify(builder.buildAllResources(DocumentsBucket("acct", "us-west-2")))
        assertDeploymentExists("grafana")
    }

    @Test
    @Order(22)
    fun `should apply the account compactor resources`() {
        val jar = "0".repeat(64)
        // The pod mounts its scratch host paths with type Directory and the agent jar with type File.
        Scratch.entries.forEach { k3s.execInContainer("mkdir", "-p", it.hostPath) }
        k3s.execInContainer("sh", "-c", "mkdir -p ${CompactorAgentJar.AGENT_DIR} && touch ${CompactorAgentJar(jar).hostPath}")

        applyAndVerify(CompactorManifestBuilder(templateService).buildAllResources(CompactorAgentJar(jar), "us-west-2"))

        assertConfigMapExists(CompactorManifestBuilder.CONFIGMAP_NAME, CompactorManifestBuilder.GATE_SCRIPT)
        assertDeploymentExists(CompactorManifestBuilder.NAME)
    }

    /**
     * Every image the account compactor's pod runs can be pulled by K3s's containerd, as the control
     * node pulls it: the JRE the lease agent runs on, the static busybox the gate runs with, and the
     * Grafana images whose binaries the gate starts. A wrong name or a removed tag fails here, not
     * as an ImagePullBackOff during `up`.
     */
    @Test
    @Order(22)
    fun `every account compactor image can be pulled`() {
        val pod =
            CompactorManifestBuilder(templateService)
                .buildDeployment(CompactorAgentJar("0".repeat(64)), "us-west-2")
                .spec.template.spec
        val images = (pod.initContainers + pod.containers).map { it.image }.distinct()

        assertThat(images).contains(Constants.Compactor.AGENT_IMAGE, Constants.Compactor.GATE_IMAGE)
        assertThat(images).allSatisfy { image ->
            val result = k3s.execInContainer("crictl", "pull", image)
            assertThat(result.exitCode).describedAs("crictl pull $image: ${result.stderr}").isZero()
        }
    }

    // -----------------------------------------------------------------------
    // Phase 2b: PV lifecycle — verify stale claimRef recycling works
    // -----------------------------------------------------------------------

    @Test
    @Order(23)
    fun `PV with stale claimRef should rebind after clearing UID`() {
        val pvName = "pv-lifecycle-test"
        val pvcName = "pvc-lifecycle-test"

        // 1. Create a local-storage PV pre-bound to a PVC name (simulating workload start)
        val pv =
            PersistentVolumeBuilder()
                .withNewMetadata()
                .withName(pvName)
                .endMetadata()
                .withNewSpec()
                .addToCapacity("storage", Quantity("1Gi"))
                .withAccessModes("ReadWriteOnce")
                .withPersistentVolumeReclaimPolicy("Retain")
                .withStorageClassName("local-storage")
                .withNewLocal()
                .withPath("/tmp/pv-lifecycle-test")
                .endLocal()
                .withNewClaimRef()
                .withName(pvcName)
                .withNamespace(DEFAULT_NAMESPACE)
                .endClaimRef()
                .withNewNodeAffinity()
                .withNewRequired()
                .addNewNodeSelectorTerm()
                .addNewMatchExpression()
                .withKey(Constants.NODE_ORDINAL_LABEL)
                .withOperator("In")
                .withValues("0")
                .endMatchExpression()
                .endNodeSelectorTerm()
                .endRequired()
                .endNodeAffinity()
                .endSpec()
                .build()
        client.persistentVolumes().resource(pv).create()
        k3s.execInContainer("mkdir", "-p", "/tmp/pv-lifecycle-test")

        // 2. Create a matching PVC — it should bind to the pre-bound PV
        val pvc = claim(pvcName, storageClass = "local-storage")
        client.persistentVolumeClaims().resource(pvc).create()

        // Wait for the PVC to bind
        waitForPvcBound(pvcName, timeoutSeconds = 30)

        // Verify PV now has a UID in its claimRef (K8s filled it in)
        val boundPv = client.persistentVolumes().withName(pvName).get()
        assertThat(boundPv.spec.claimRef.uid).isNotNull()

        // 3. Delete the PVC (simulating "clickhouse stop")
        deleteClaim(pvcName)

        // Wait for PV to transition to Released
        waitForPvPhase(pvName, "Released", timeoutSeconds = 30)

        // 4. Clear just the UID (the fix from clearStaleClaimRefUid)
        client.persistentVolumes().withName(pvName).edit { editPv ->
            editPv.spec.claimRef.uid = null
            editPv.spec.claimRef.resourceVersion = null
            editPv
        }

        // 5. Create a new PVC with the same name (simulating "clickhouse start")
        client.persistentVolumeClaims().resource(pvc).create()

        // 6. Verify it binds — this is the core assertion
        waitForPvcBound(pvcName, timeoutSeconds = 30)

        val reboundPv = client.persistentVolumes().withName(pvName).get()
        assertThat(reboundPv.status.phase).isEqualTo("Bound")
        assertThat(reboundPv.spec.claimRef.uid).isNotNull()

        // Cleanup
        deleteClaim(pvcName)
        client.persistentVolumes().withName(pvName).delete()
    }

    @Test
    @Order(24)
    fun `createLocalPersistentVolumes recycles stale PVs via service layer`() {
        val storageOps = createStorageOperations()
        val config =
            PersistentVolumeConfig(
                dbName = "recycletest",
                localPath = "/tmp/recycletest",
                count = 1,
                storageSize = "1Gi",
                namespace = DEFAULT_NAMESPACE,
                volumeClaimTemplateName = "data",
            )
        k3s.execInContainer("mkdir", "-p", "/tmp/recycletest")

        // First call: creates the PV
        storageOps.createLocalPersistentVolumes(config).getOrThrow()
        val pvName = "data-recycletest-0"
        assertThat(client.persistentVolumes().withName(pvName).get()).isNotNull

        // Create and bind a PVC, then delete it (simulating stop)
        val pvc = claim(pvName, storageClass = "local-storage")
        client.persistentVolumeClaims().resource(pvc).create()
        waitForPvcBound(pvName, timeoutSeconds = 30)
        deleteClaim(pvName)
        waitForPvPhase(pvName, "Released", timeoutSeconds = 30)

        // Second call: should detect stale claimRef and clear the UID
        storageOps.createLocalPersistentVolumes(config).getOrThrow()

        // Verify the PV's claimRef UID was cleared (pre-bound state)
        val recycledPv = client.persistentVolumes().withName(pvName).get()
        assertThat(recycledPv.spec.claimRef.uid).isNull()
        assertThat(recycledPv.spec.claimRef.name).isEqualTo(pvName)

        // Verify a new PVC can bind
        client.persistentVolumeClaims().resource(pvc).create()
        waitForPvcBound(pvName, timeoutSeconds = 30)

        // Cleanup
        deleteClaim(pvName)
        client.persistentVolumes().withName(pvName).delete()
    }

    /**
     * db and app nodes both carry `easydblab.com/node-ordinal`, so a db PV pinned only by ordinal
     * was satisfiable on app0: a 3-broker Kafka put a broker there, which then failed to mount
     * `/mnt/db1/kafka`. A platform PV requires its node pool (`type`) as well as its ordinal.
     */
    @Test
    @Order(25)
    fun `a db platform PV binds only on a db node with its ordinal, not an app node with the same ordinal`() {
        val storageOps = createStorageOperations()
        storageOps.ensureLocalStorageWfcClass().getOrThrow()
        val nodeName =
            client
                .nodes()
                .list()
                .items
                .single()
                .metadata.name
        val kit = "affinitytest"
        val pvName = "data-$kit-0"
        k3s.execInContainer("mkdir", "-p", "/tmp/$kit")
        val labelKeys = listOf(Constants.NODE_ORDINAL_LABEL, Constants.NODE_TYPE_LABEL)
        val originalLabels =
            client
                .nodes()
                .withName(nodeName)
                .get()
                .metadata.labels
                .filterKeys { it in labelKeys }
        labelNode(nodeName, mapOf(Constants.NODE_ORDINAL_LABEL to "0", Constants.NODE_TYPE_LABEL to "app"))
        try {
            storageOps
                .createLocalPersistentVolumes(
                    PersistentVolumeConfig(
                        dbName = kit,
                        localPath = "/tmp/$kit",
                        count = 1,
                        storageSize = "1Gi",
                        storageClass = Constants.K8s.LOCAL_STORAGE_WFC_CLASS,
                        namespace = DEFAULT_NAMESPACE,
                        nodeType = "db",
                    ),
                ).getOrThrow()
            createClaimAndConsumer(kit, storageClass = Constants.K8s.LOCAL_STORAGE_WFC_CLASS)

            // The only node is an app node with ordinal 0: the scheduler must not place the pod there.
            Thread.sleep(UNSCHEDULABLE_WAIT_MS)
            assertThat(pvcPhase(pvName)).isEqualTo("Pending")

            labelNode(nodeName, mapOf(Constants.NODE_TYPE_LABEL to "db"))
            waitForPvcBound(pvName, timeoutSeconds = 90)
        } finally {
            deleteClaimAndConsumer(kit)
            client.persistentVolumes().withName(pvName).delete()
            // Restore what the earlier setup test labelled the node with for the tests that follow.
            unlabelNode(nodeName, labelKeys)
            labelNode(nodeName, originalLabels)
        }
    }

    /**
     * Every kit's platform PVs share one storage class, so neo4j's PVC bound postgres-duckdb's PV.
     * A platform PV carries its kit's label, and a kit's PVC selecting that label binds only its
     * own kit's PV, even when another kit's PV is Available first.
     */
    @Test
    @Order(26)
    fun `a kit's claim selecting its kit label binds its own PV, not another kit's available PV`() {
        val storageOps = createStorageOperations()
        val kits = listOf("reservedother", "reservedown")
        kits.forEach { kit ->
            k3s.execInContainer("mkdir", "-p", "/tmp/$kit")
            storageOps
                .createLocalPersistentVolumes(
                    PersistentVolumeConfig(
                        dbName = kit,
                        localPath = "/tmp/$kit",
                        count = 1,
                        storageSize = "1Gi",
                        namespace = DEFAULT_NAMESPACE,
                    ),
                ).getOrThrow()
        }
        try {
            val claim = claim("claim-reservedown", Constants.K8s.LOCAL_STORAGE_CLASS, kitLabel = "reservedown")
            client.persistentVolumeClaims().resource(claim).create()
            waitForPvcBound("claim-reservedown", timeoutSeconds = 30)

            assertThat(
                client
                    .persistentVolumeClaims()
                    .inNamespace(DEFAULT_NAMESPACE)
                    .withName("claim-reservedown")
                    .get()
                    .spec.volumeName,
            ).isEqualTo("data-reservedown-0")
            assertThat(
                client
                    .persistentVolumes()
                    .withName("data-reservedother-0")
                    .get()
                    .status.phase,
            ).isEqualTo("Available")
        } finally {
            deleteClaim("claim-reservedown")
            kits.forEach { client.persistentVolumes().withName("data-$it-0").delete() }
        }
    }

    /**
     * `up` labels each node with a merge patch, not a read-then-write `edit()`, so a kubelet
     * status update between the read and the write cannot fail it with 409 Conflict.
     */
    @Test
    @Order(27)
    fun `labelling a node adds its labels and keeps the ones it had`() {
        val nodeName =
            client
                .nodes()
                .list()
                .items
                .single()
                .metadata.name
        val before =
            client
                .nodes()
                .withName(nodeName)
                .get()
                .metadata.labels
        val clientProvider = WorkspaceK8s.provider(k3s.kubeConfigYaml)
        val key = "easydblab.test/label-merge"
        try {
            DefaultK8sManifestOperations(clientProvider, EventBus()).labelNode(nodeName, mapOf(key to "yes")).getOrThrow()

            val after =
                client
                    .nodes()
                    .withName(nodeName)
                    .get()
                    .metadata.labels
            assertThat(after).containsAllEntriesOf(before).containsEntry(key, "yes")
        } finally {
            unlabelNode(nodeName, listOf(key))
        }
    }

    /**
     * A kit `label` step labels every node through one client. A node that is not in the cluster
     * fails on its own, named, and the nodes after it are still labelled.
     */
    @Test
    @Order(28)
    fun `labelling several nodes labels each one and reports a missing node by name`() {
        val nodeName =
            client
                .nodes()
                .list()
                .items
                .single()
                .metadata.name
        val key = "easydblab.test/label-many"
        try {
            val outcomes =
                DefaultK8sManifestOperations(WorkspaceK8s.provider(k3s.kubeConfigYaml), EventBus())
                    .labelNodes(listOf("no-such-node", nodeName), mapOf(key to "yes"))

            assertThat(outcomes.keys).containsExactly("no-such-node", nodeName)
            assertThat(outcomes.getValue("no-such-node").exceptionOrNull()).hasMessageContaining("Node no-such-node not found")
            assertThat(outcomes.getValue(nodeName).isSuccess).isTrue()
            assertThat(
                client
                    .nodes()
                    .withName(nodeName)
                    .get()
                    .metadata.labels,
            ).containsEntry(key, "yes")
        } finally {
            unlabelNode(nodeName, listOf(key))
        }
    }

    private fun createStorageOperations(): DefaultK8sStorageOperations {
        val mockClientProvider = WorkspaceK8s.provider(k3s.kubeConfigYaml)
        return DefaultK8sStorageOperations(
            mockClientProvider,
            EventBus(),
        )
    }
}

/** How long a pod the scheduler must not place is given before its claim is checked still Pending. */
private const val UNSCHEDULABLE_WAIT_MS = 15_000L
