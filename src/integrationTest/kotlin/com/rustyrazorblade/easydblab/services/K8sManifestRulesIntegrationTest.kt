package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.beyla.BeylaManifestBuilder
import com.rustyrazorblade.easydblab.configuration.compactor.CompactorAgentJar
import com.rustyrazorblade.easydblab.configuration.compactor.CompactorManifestBuilder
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
import com.rustyrazorblade.easydblab.kits.BuiltinKitFixture
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.api.model.apps.Deployment
import io.fabric8.kubernetes.client.utils.KubernetesSerialization
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

/**
 * The resource rules every manifest the tool applies must follow: no database workload sets a CPU
 * or memory request or limit, and every Deployment uses the Recreate strategy that hostNetwork
 * pods need. They read the rendered manifests only, so they need no cluster.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class K8sManifestRulesIntegrationTest {
    private lateinit var templateService: TemplateService

    @BeforeAll
    fun setup() {
        val mockClusterStateManager = mock<ClusterStateManager>()
        whenever(mockClusterStateManager.load()).thenReturn(
            ClusterState(name = "test"),
        )
        templateService = TemplateService(mockClusterStateManager, TestProfiles.awsAccessOf(TestProfiles.profile(keyName = "")))
    }

    /**
     * A database must use all of its node's hardware, so no database workload may set a CPU or memory
     * request or limit. Observability and other control-node pods may, since they share the control
     * node; Tempo does.
     *
     * A database workload is every object rendered from a built-in kit whose `kit.yaml` declares
     * `type: db`, so a new database kit is checked without a change here. The operator custom
     * resources those kits apply (CNPG `Cluster`, `ClickHouseInstallation`, `TidbCluster`,
     * `KafkaNodePool`) put a pod's resources at different paths, so each object's whole tree is
     * walked by [computeResourcePaths]. `storage` is allowed: it sizes a claim, not a pod's share of
     * its node.
     */
    @Test
    @Order(41)
    fun `no database workload should set CPU or memory requests or limits`(
        @TempDir profileHome: File,
    ) {
        val context = Context(profileHome, workingDirectory = profileHome)
        val resolver = InstallTemplateResolver(context, KitSourcesProvider(context))
        val dbKits =
            resolver
                .listAvailableTemplates()
                .mapNotNull { resolver.loadInstallConfig(resolver.resolve(it)) }
                .filter { it.type == KitType.DB }
        assertThat(dbKits.map { it.name })
            .contains("clickhouse", "ferrosa", "ignite3", "kafka", "memcached", "neo4j", "postgres", "tidb")

        val violations =
            dbKits.flatMap { kit ->
                val fixture = BuiltinKitFixture(kit.name, templateService)
                resolver
                    .listTemplateFiles(resolver.resolve(kit.name))
                    .map { it.name }
                    .filter { it.endsWith(".yaml.template") && "/" !in it }
                    .flatMap { fixture.render(it, DB_KIT_INSTALL_TIME_VARS) }
                    .flatMap { obj -> computeResourcePaths(obj).map { "${kit.name}: ${obj.kind}/${obj.metadata?.name} $it" } }
            }

        assertThat(violations)
            .withFailMessage(
                "Database workloads must never set CPU or memory requests or limits:\n${violations.joinToString("\n")}",
            ).isEmpty()
    }

    @Test
    @Order(42)
    fun `the database resource check finds a container memory limit`() {
        val tempo = TempoManifestBuilder(templateService).buildAllResources().filterIsInstance<Deployment>()

        assertThat(tempo.flatMap { computeResourcePaths(it) })
            .contains("spec.template.spec.containers[0].resources.limits.memory")
    }

    @Test
    @Order(43)
    fun `all deployments should use Recreate strategy for hostNetwork compatibility`() {
        val allResources = collectAllResources()
        val violations = mutableListOf<String>()

        for (resource in allResources) {
            if (resource is Deployment) {
                val strategy = resource.spec?.strategy?.type
                if (strategy != "Recreate") {
                    violations.add(
                        "Deployment/${resource.metadata?.name} has strategy '$strategy' " +
                            "(must be 'Recreate' for hostNetwork port binding)",
                    )
                }
            }
        }

        assertThat(violations)
            .withFailMessage(
                "All Deployments must use Recreate strategy to avoid port conflicts:\n" +
                    violations.joinToString("\n"),
            ).isEmpty()
    }

    private fun collectAllResources(): List<HasMetadata> =
        JournaldOtelManifestBuilder(templateService).buildAllResources() +
            OtelManifestBuilder(templateService).buildAllResources() +
            EbpfExporterManifestBuilder().buildAllResources() +
            MimirManifestBuilder(templateService).buildAllResources() +
            LokiManifestBuilder(templateService).buildAllResources() +
            TempoManifestBuilder(templateService).buildAllResources() +
            RegistryManifestBuilder().buildAllResources() +
            S3ManagerManifestBuilder(templateService).buildAllResources() +
            BeylaManifestBuilder(templateService).buildAllResources() +
            PyroscopeManifestBuilder(templateService).buildAllResources() +
            YaceManifestBuilder(templateService).buildAllResources() +
            KubeStateMetricsManifestBuilder().buildAllResources() +
            CompactorManifestBuilder(templateService).buildAllResources(CompactorAgentJar("0".repeat(64)), "us-west-2") +
            GrafanaManifestBuilder(templateService).buildAllResources(DocumentsBucket("acct", "us-west-2"))

    /**
     * Every compute quota [resource] sets, as a dotted path such as
     * `spec.template.spec.containers[0].resources.limits.memory`. A quota is any entry other than
     * `storage` in a `requests` or `limits` map anywhere in the object's tree. The tree is walked
     * rather than a known path read because operator custom resources place them differently: the
     * TiDB operator puts `requests` and `limits` directly on each component's spec.
     */
    private fun computeResourcePaths(resource: HasMetadata): List<String> =
        quotaPaths(KubernetesSerialization().convertValue(resource, Map::class.java), "")

    private fun quotaPaths(
        node: Any?,
        path: String,
    ): List<String> =
        when (node) {
            is Map<*, *> ->
                node.entries.flatMap { (key, value) ->
                    val child = if (path.isEmpty()) "$key" else "$path.$key"
                    when {
                        key in QUOTA_KEYS && value is Map<*, *> ->
                            value.keys.filterNot { it == "storage" }.map { "$child.$it" }
                        else -> quotaPaths(value, child)
                    }
                }
            is List<*> -> node.flatMapIndexed { index, value -> quotaPaths(value, "$path[$index]") }
            else -> emptyList()
        }
}

/** The keys under which K8s and the database operators hold a workload's compute quota. */
private val QUOTA_KEYS = setOf("requests", "limits")

/**
 * The variables `kit install` computes rather than reads from arg defaults (the postgres extension's
 * image, uid and ports, and tidb's replica count, which defaults to the db node count); their values
 * do not affect resources.
 */
private val DB_KIT_INSTALL_TIME_VARS =
    mapOf(
        "IMAGE" to "ghcr.io/cloudnative-pg/postgresql:17",
        "PG_MAJOR_VERSION" to "17",
        "POSTGRES_UID" to "26",
        "POSTGRES_GID" to "26",
        "SHARED_PRELOAD_LIBRARIES" to "[]",
        "POST_INIT_SQL" to "[]",
        "POSTGRES_PORT" to "30432",
        "METRICS_PORT" to "30987",
        "REPLICAS" to "3",
    )
