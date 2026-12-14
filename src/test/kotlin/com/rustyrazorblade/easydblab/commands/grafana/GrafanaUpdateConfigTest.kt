package com.rustyrazorblade.easydblab.commands.grafana

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.beyla.BeylaManifestBuilder
import com.rustyrazorblade.easydblab.configuration.compactor.CompactorAgentJarFile
import com.rustyrazorblade.easydblab.configuration.compactor.CompactorManifestBuilder
import com.rustyrazorblade.easydblab.configuration.ebpfexporter.EbpfExporterManifestBuilder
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
import com.rustyrazorblade.easydblab.services.CompactorAgentInstaller
import com.rustyrazorblade.easydblab.services.CompactorStage
import com.rustyrazorblade.easydblab.services.ConfigChangeReport
import com.rustyrazorblade.easydblab.services.DashboardInstallContextFactory
import com.rustyrazorblade.easydblab.services.DefaultObservabilityStackService
import com.rustyrazorblade.easydblab.services.GrafanaDeployService
import com.rustyrazorblade.easydblab.services.InMemoryObjectStore
import com.rustyrazorblade.easydblab.services.K8sClientProvider
import com.rustyrazorblade.easydblab.services.K8sService
import com.rustyrazorblade.easydblab.services.ObservabilityStackService
import com.rustyrazorblade.easydblab.services.TenantDirectory
import io.fabric8.kubernetes.api.model.ConfigMap
import io.fabric8.kubernetes.api.model.ConfigMapList
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.dsl.AnyNamespaceOperation
import io.fabric8.kubernetes.client.dsl.FilterWatchListDeletable
import io.fabric8.kubernetes.client.dsl.MixedOperation
import io.fabric8.kubernetes.client.dsl.Resource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.nio.file.Files

/**
 * Test suite for GrafanaUpdateConfig command.
 *
 * Uses real manifest builders (never mock configuration classes) with
 * mocked K8sService to verify the full observability stack is applied.
 */
class GrafanaUpdateConfigTest : BaseKoinTest() {
    private lateinit var mockDashboardService: GrafanaDeployService
    private lateinit var mockClusterStateManager: ClusterStateManager
    private lateinit var mockK8sService: K8sService
    private lateinit var mockK8sClientProvider: K8sClientProvider
    private lateinit var mockK8sClient: KubernetesClient

    private val testControlHost =
        ClusterHost(
            publicIp = "54.123.45.67",
            privateIp = "10.0.1.5",
            alias = "control0",
            availabilityZone = "us-west-2a",
            instanceId = "i-test123",
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single { mock<GrafanaDeployService>().also { mockDashboardService = it } }
                single { mock<ClusterStateManager>().also { mockClusterStateManager = it } }
                single { mock<K8sService>().also { mockK8sService = it } }
                single { mock<K8sClientProvider>().also { mockK8sClientProvider = it } }

                // Real TemplateService — never mock configuration classes
                single { TemplateService(get()) }

                // Real manifest builders
                single { BeylaManifestBuilder(get()) }
                single { EbpfExporterManifestBuilder() }
                single { JournaldOtelManifestBuilder(get()) }
                single { OtelManifestBuilder(get()) }
                single { PyroscopeManifestBuilder(get()) }
                single { TempoManifestBuilder(get()) }
                single { MimirManifestBuilder(get()) }
                single { LokiManifestBuilder(get()) }
                single { RegistryManifestBuilder() }
                single { S3ManagerManifestBuilder(get()) }
                single { YaceManifestBuilder(get()) }
                single { KubeStateMetricsManifestBuilder() }
                single { ConfigChangeReport(get<K8sService>(), get()) }

                // Real service under test — the command is a thin wrapper over it. RemoteOperationsService,
                // User, and EventBus come from BaseKoinTest's core mocks via get().
                single<ObservabilityStackService> {
                    DefaultObservabilityStackService(
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        DashboardInstallContextFactory(TenantDirectory(InMemoryObjectStore())),
                        CompactorStage(
                            CompactorManifestBuilder(get()),
                            CompactorAgentInstaller(get(), get()),
                            bucketRegion = { "us-west-2" },
                            agentJar = {
                                CompactorAgentJarFile(
                                    Files.writeString(tempDir.toPath().resolve("compactor-lease.jar"), "agent"),
                                )
                            },
                        ),
                    )
                }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockDashboardService = getKoin().get()
        mockClusterStateManager = getKoin().get()
        mockK8sService = getKoin().get()
        mockK8sClientProvider = getKoin().get()

        mockK8sClient = mock()
        val mockConfigMapOps =
            mock<MixedOperation<ConfigMap, ConfigMapList, Resource<ConfigMap>>>()
        val mockAnyNsOps =
            mock<AnyNamespaceOperation<ConfigMap, ConfigMapList, Resource<ConfigMap>>>()
        val mockFiltered =
            mock<FilterWatchListDeletable<ConfigMap, ConfigMapList, Resource<ConfigMap>>>()
        val emptyConfigMapList = ConfigMapList().also { it.items = mutableListOf() }

        whenever(mockK8sClient.configMaps()).thenReturn(mockConfigMapOps)
        whenever(mockConfigMapOps.inAnyNamespace()).thenReturn(mockAnyNsOps)
        whenever(mockAnyNsOps.withLabel(any<String>(), any<String>())).thenReturn(mockFiltered)
        whenever(mockFiltered.list()).thenReturn(emptyConfigMapList)
        whenever(mockK8sClientProvider.createClient()).thenReturn(mockK8sClient)

        // The service writes the runtime cluster-config ConfigMap before applying the stack; stub it
        // so an unstubbed Result does not NPE inside the deploy path.
        whenever(mockK8sService.createConfigMap(any(), any(), any(), any()))
            .thenReturn(Result.success(Unit))
        // Nothing is running yet: every workload reports its configuration as changed.
        whenever(mockK8sService.workloadConfigHashes(any(), any())).thenReturn(Result.success(emptyMap()))
    }

    @Test
    fun `execute fails when no control nodes exist`() {
        val emptyState =
            ClusterState(
                name = "test-cluster",
                target = TestProfiles.awsTarget(),
                hosts = mutableMapOf(),
            )

        whenever(mockClusterStateManager.load()).thenReturn(emptyState)

        val command = GrafanaUpdateConfig()

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No control nodes found")
    }

    @Test
    fun `execute applies all observability resources and dashboards`() {
        val stateWithControl =
            ClusterState(
                name = "test-cluster",
                target = TestProfiles.awsTarget(),
                s3Bucket = "easy-db-lab-test",
                hosts =
                    mutableMapOf(
                        ServerType.Control to listOf(testControlHost),
                    ),
            )

        whenever(mockClusterStateManager.load()).thenReturn(stateWithControl)
        whenever(mockK8sService.applyResource(any<HasMetadata>())).thenReturn(Result.success(Unit))
        whenever(mockDashboardService.deploy(any(), any(), any())).thenReturn(Result.success(Unit))
        whenever(mockK8sService.rolloutRestartDeployment(any(), any())).thenReturn(Result.success(Unit))
        whenever(mockK8sService.rolloutRestartDaemonSet(any(), any())).thenReturn(Result.success(Unit))
        whenever(mockK8sService.waitForPodsReady(any())).thenReturn(Result.success(Unit))

        val command = GrafanaUpdateConfig()
        command.execute()

        // Verify Fabric8 resources were applied (all builders produce multiple resources)
        verify(mockK8sService, atLeastOnce()).applyResource(any<HasMetadata>())
        verify(mockDashboardService).deploy(any(), any(), any())

        // Nothing is force-restarted: a workload rolls only when its configuration hash changes.
        verify(mockK8sService, never()).rolloutRestartDeployment(any(), any())
        verify(mockK8sService, never()).rolloutRestartDaemonSet(any(), any())

        // Verify success is gated on the stack reaching Ready
        verify(mockK8sService).waitForPodsReady(any())
    }

    /** A `grafana update-config` on a cluster `up --no-setup` left bare is the first deploy, so `down` must see it. */
    @Test
    fun `execute records that the observability deploy started before it deploys`() {
        val state =
            ClusterState(
                name = "test-cluster",
                target = TestProfiles.awsTarget(),
                s3Bucket = "easy-db-lab-test",
                hosts = mutableMapOf(ServerType.Control to listOf(testControlHost)),
            )
        whenever(mockClusterStateManager.load()).thenReturn(state)
        whenever(mockK8sService.applyResource(any<HasMetadata>())).thenReturn(Result.failure(IllegalStateException("apply refused")))

        assertThatThrownBy { GrafanaUpdateConfig().execute() }.isInstanceOf(IllegalStateException::class.java)

        val change = argumentCaptor<(ClusterState) -> Unit>()
        verify(mockClusterStateManager).update(change.capture())
        val recorded = ClusterState(name = "fresh", target = TestProfiles.awsTarget())
        change.firstValue(recorded)
        assertThat(recorded.observabilityDeployStarted).isTrue()
    }

    @Test
    fun `execute fails when observability stack does not become ready`() {
        val stateWithControl =
            ClusterState(
                name = "test-cluster",
                target = TestProfiles.awsTarget(),
                s3Bucket = "easy-db-lab-test",
                hosts =
                    mutableMapOf(
                        ServerType.Control to listOf(testControlHost),
                    ),
            )

        whenever(mockClusterStateManager.load()).thenReturn(stateWithControl)
        whenever(mockK8sService.applyResource(any<HasMetadata>())).thenReturn(Result.success(Unit))
        whenever(mockDashboardService.deploy(any(), any(), any())).thenReturn(Result.success(Unit))
        whenever(mockK8sService.rolloutRestartDeployment(any(), any())).thenReturn(Result.success(Unit))
        whenever(mockK8sService.rolloutRestartDaemonSet(any(), any())).thenReturn(Result.success(Unit))
        // The stack applied and restarted, but a pod never reached Ready (e.g. Grafana CrashLoopBackOff).
        whenever(mockK8sService.waitForPodsReady(any()))
            .thenReturn(
                Result.failure(
                    IllegalStateException("Pod grafana-xyz container grafana is in CrashLoopBackOff state"),
                ),
            )

        val command = GrafanaUpdateConfig()

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Observability stack did not become ready")
            .hasMessageContaining("CrashLoopBackOff")
    }

    @Test
    fun `execute fails when applyResource fails`() {
        val stateWithControl =
            ClusterState(
                name = "test-cluster",
                target = TestProfiles.awsTarget(),
                s3Bucket = "easy-db-lab-test",
                hosts =
                    mutableMapOf(
                        ServerType.Control to listOf(testControlHost),
                    ),
            )

        whenever(mockClusterStateManager.load()).thenReturn(stateWithControl)
        whenever(mockK8sService.applyResource(any<HasMetadata>()))
            .thenReturn(Result.failure(RuntimeException("server side apply failed")))

        val command = GrafanaUpdateConfig()

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("server side apply failed")
    }

    @Test
    fun `execute fails when uploadDashboards fails`() {
        val stateWithControl =
            ClusterState(
                name = "test-cluster",
                target = TestProfiles.awsTarget(),
                s3Bucket = "easy-db-lab-test",
                hosts =
                    mutableMapOf(
                        ServerType.Control to listOf(testControlHost),
                    ),
            )

        whenever(mockClusterStateManager.load()).thenReturn(stateWithControl)
        whenever(mockK8sService.applyResource(any<HasMetadata>())).thenReturn(Result.success(Unit))
        whenever(mockDashboardService.deploy(any(), any(), any()))
            .thenReturn(Result.failure(RuntimeException("Upload failed")))

        val command = GrafanaUpdateConfig()

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Failed to upload dashboards")
    }

    @Test
    fun `execute refuses on a telemetry-redirect cluster`() {
        // A redirect cluster has no local Grafana or backends to reconfigure, so the operator-facing
        // reconfigure command must refuse rather than apply anything or upload dashboards.
        val redirectState =
            ClusterState(
                name = "test-cluster",
                s3Bucket = "easy-db-lab-test",
                hosts =
                    mutableMapOf(
                        ServerType.Control to listOf(testControlHost),
                    ),
                initConfig =
                    InitConfig(
                        target = AwsInitConfig(),
                        telemetryRedirect = TelemetryRedirect.fromBaseHost("10.0.0.9"),
                    ),
                target = TestProfiles.awsTarget(),
            )

        whenever(mockClusterStateManager.load()).thenReturn(redirectState)

        val command = GrafanaUpdateConfig()

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("telemetry-redirect")

        verify(mockK8sService, never()).applyResource(any<HasMetadata>())
        verify(mockDashboardService, never()).deploy(any(), any(), any())
    }
}
