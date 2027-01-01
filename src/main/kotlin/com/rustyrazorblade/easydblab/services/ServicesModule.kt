package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.beyla.BeylaManifestBuilder
import com.rustyrazorblade.easydblab.configuration.compactor.CompactorAgentJarFile
import com.rustyrazorblade.easydblab.configuration.compactor.CompactorManifestBuilder
import com.rustyrazorblade.easydblab.configuration.ebpfexporter.EbpfExporterManifestBuilder
import com.rustyrazorblade.easydblab.configuration.grafana.GrafanaDashboardCatalog
import com.rustyrazorblade.easydblab.configuration.grafana.GrafanaDashboardTreeWriter
import com.rustyrazorblade.easydblab.configuration.grafana.GrafanaManifestBuilder
import com.rustyrazorblade.easydblab.configuration.kubestatemetrics.KubeStateMetricsManifestBuilder
import com.rustyrazorblade.easydblab.configuration.loki.LokiManifestBuilder
import com.rustyrazorblade.easydblab.configuration.mimir.MimirManifestBuilder
import com.rustyrazorblade.easydblab.configuration.otel.JournaldOtelManifestBuilder
import com.rustyrazorblade.easydblab.configuration.otel.OtelManifestBuilder
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedProfiles
import com.rustyrazorblade.easydblab.configuration.profile.activeLocation
import com.rustyrazorblade.easydblab.configuration.pyroscope.PyroscopeManifestBuilder
import com.rustyrazorblade.easydblab.configuration.registry.RegistryManifestBuilder
import com.rustyrazorblade.easydblab.configuration.s3manager.S3ManagerManifestBuilder
import com.rustyrazorblade.easydblab.configuration.sidecar.SidecarManifestBuilder
import com.rustyrazorblade.easydblab.configuration.tempo.TempoManifestBuilder
import com.rustyrazorblade.easydblab.configuration.yace.YaceManifestBuilder
import com.rustyrazorblade.easydblab.driver.CqlSessionFactory
import com.rustyrazorblade.easydblab.driver.DefaultCqlSessionFactory
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.network.SocketTcpReachabilityProbe
import com.rustyrazorblade.easydblab.network.TcpReachabilityProbe
import com.rustyrazorblade.easydblab.providers.aws.AccountIdentity
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.providers.docker.Docker
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.proxy.HttpClientFactory
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.services.aws.AwsS3BucketService
import com.rustyrazorblade.easydblab.services.aws.BucketRegion
import com.rustyrazorblade.easydblab.services.aws.EC2InstanceService
import com.rustyrazorblade.easydblab.services.aws.EMRProvisioningService
import com.rustyrazorblade.easydblab.services.aws.OpenSearchService
import com.rustyrazorblade.easydblab.services.bringup.k3s.ControlPlaneConnector
import com.rustyrazorblade.easydblab.services.bringup.k3s.ControlPlaneTools
import com.rustyrazorblade.easydblab.services.bringup.k3s.Fabric8ControlPlaneConnector
import com.rustyrazorblade.easydblab.services.bringup.k3s.K3sBringUpSteps
import com.rustyrazorblade.easydblab.services.cassandraversions.AxonOpsAgents
import com.rustyrazorblade.easydblab.services.cassandraversions.CassandraInstaller
import com.rustyrazorblade.easydblab.services.cassandraversions.CassandraNodeRestorer
import com.rustyrazorblade.easydblab.services.cassandraversions.CassandraVersionResolver
import com.rustyrazorblade.easydblab.services.cassandraversions.DefaultVersionSources
import com.rustyrazorblade.easydblab.services.cassandraversions.VersionSources
import com.rustyrazorblade.easydblab.services.command.CommandGates
import com.rustyrazorblade.easydblab.services.command.PostSuccessHooks
import com.rustyrazorblade.easydblab.services.command.ProcessExit
import com.rustyrazorblade.easydblab.services.documents.DefaultDocumentService
import com.rustyrazorblade.easydblab.services.documents.DocumentService
import com.rustyrazorblade.easydblab.services.packer.PackerImage
import com.rustyrazorblade.easydblab.services.profilereads.pyroscope.PyroscopeProfileQueryService
import com.rustyrazorblade.easydblab.services.tracing.DurationSortSearch
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.mimir.MimirSpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.tempo.TempoTraceQueryService
import okhttp3.OkHttpClient
import org.koin.core.module.dsl.factoryOf
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.binds
import org.koin.dsl.module
import java.time.Clock
import java.time.ZoneId
import kotlin.system.exitProcess

/**
 * Koin module for registering business services.
 *
 * This module provides service-layer components that encapsulate
 * business logic and orchestrate operations across multiple infrastructure
 * components (SSH, Docker, AWS, etc.).
 */
val servicesModule =
    module {
        // The wall clock and the zone the read commands resolve --since/--start/--end against
        single<Clock> { Clock.systemUTC() }
        single<ZoneId> { ZoneId.systemDefault() }

        // The account compactor's lease, read from the account bucket in its own region
        factory {
            val source = get<CompactorLeaseSource>()
            CompactorLeaseReader(regionOf = source::regionOf, leaseIn = source::leaseIn)
        }

        // Resource manager for centralized cleanup - must be singleton
        singleOf(::DefaultResourceManager) bind ResourceManager::class

        // One per graph: `profile setup --name` asks the composition root to run once more
        single { ProfileRestartRequest() }

        factoryOf(::DefaultCassandraService) bind CassandraService::class
        factoryOf(::DefaultCassandraProfilingService) bind CassandraProfilingService::class
        factory { NodeTuningFiles() }
        factoryOf(::NodeSetupService)

        // The image Packer runs in, chosen by SSH transport - factory, bound to the caller's Docker
        factory { (docker: Docker) -> PackerImage(docker) }
        // Singleton: CiliumService records the install window on it during K3s bring-up and `up`
        // posts the annotations later, after Grafana is deployed, so the state must be shared.
        single { CiliumInstallAnnotator(get(), get()) }
        single { LokiPushClient(get()) }
        single<AnnotationMirror> { DefaultAnnotationMirror(get(), get<GrafanaClient>(), get(), get()) }
        factory<CiliumService> { DefaultCiliumService(get(), get(), get(), get()) }
        factory<CiliumInspectionService> { DefaultCiliumInspectionService(get()) }
        factory { CiliumNodeImageCheck(get()) }
        // helm and kubectl run on the control node over SSH.
        single<ClusterTooling> { SshClusterTooling(get(), get()) }
        factory<HelmService> { DefaultHelmService(get()) }
        factory<KubectlService> { DefaultKubectlService(get()) }
        // Explicit factory (not factoryOf) so the daemonStartupDelay constructor default applies
        // instead of Koin trying to resolve a Duration binding.
        factory<TailscaleService> { DefaultTailscaleService(get(), get()) }

        // Reads the Tailscale client on the developer's own machine. Explicit factory so the
        // constructor defaults (the real CLI runner, the status timeout) apply.
        factory<LocalTailscaleClient> { DefaultLocalTailscaleClient() }
        factory { ProvisioningPreflight(get(), get(), get(), get()) }
        factory<LocalSsmTooling> { DefaultLocalSsmTooling() }

        // Proves this machine has a route to the cluster's private network before `up` relies
        // on one. Short timeout: this is a fail-fast check, not a wait-for-ready loop.
        factory<TcpReachabilityProbe> { SocketTcpReachabilityProbe(Constants.Tailscale.REACHABILITY_TIMEOUT_MS) }

        // CQL session factory and service - singleton for session caching in REPL/Server mode
        singleOf(::DefaultCqlSessionFactory) bind CqlSessionFactory::class
        singleOf(::DefaultCqlSessionService) bind CqlSessionService::class

        factoryOf(::EC2RegistryService) bind RegistryService::class
        factoryOf(::DefaultK3sService) bind K3sService::class
        factoryOf(::DefaultK3sAgentService) bind K3sAgentService::class
        single { K8sClientProvider(get(), get()) }
        factory<ManagedKubeconfig> { ServiceAccountKubeconfig(get<Context>().workingDirectory, get()) }
        factory { PodNetworkTuning(get(), Fabric8PodSysctlProbe(get()), get()) }
        factoryOf(::DefaultK8sService).binds(
            arrayOf(
                K8sService::class,
                K8sManifestOperations::class,
                K8sJobOperations::class,
                K8sNamespaceOperations::class,
                K8sStorageOperations::class,
                K8sPodOperations::class,
                K8sReadOperations::class,
            ),
        )
        factoryOf(::BeylaManifestBuilder)
        factoryOf(::EbpfExporterManifestBuilder)
        // One classpath scan per process: the set of dashboard files cannot change at runtime.
        single { GrafanaDashboardCatalog.discover() }
        factoryOf(::GrafanaDashboardTreeWriter)
        factoryOf(::DefaultGrafanaDashboardTreeUploader) bind GrafanaDashboardTreeUploader::class
        factoryOf(::GrafanaManifestBuilder)
        factoryOf(::JournaldOtelManifestBuilder)
        factoryOf(::OtelManifestBuilder)
        factoryOf(::PyroscopeManifestBuilder)
        factoryOf(::RegistryManifestBuilder)
        factoryOf(::S3ManagerManifestBuilder)
        factoryOf(::TempoManifestBuilder)
        factoryOf(::MimirManifestBuilder)
        factoryOf(::LokiManifestBuilder)
        factoryOf(::YaceManifestBuilder)
        factoryOf(::KubeStateMetricsManifestBuilder)
        factoryOf(::CompactorManifestBuilder)
        factoryOf(::CompactorAgentInstaller)
        // The account compactor stage of every observability deploy: the jar this CLI shipped with, and
        // the account bucket's region, which the compactors sign for.
        factory {
            val bucketRegion = get<BucketRegion>()
            CompactorStage(get(), get(), bucketRegion::of, CompactorAgentJarFile::installed)
        }
        factoryOf(::DefaultGrafanaDeployService) bind GrafanaDeployService::class
        factoryOf(::DefaultGrafanaClient) bind GrafanaClient::class
        factory { DashboardInstallContextFactory(get()) }
        // GrafanaClient calls the Grafana API on the control node's PRIVATE IP, so its
        // client must route through the SOCKS tunnel when active. Source it from the proxied factory
        // rather than a bare OkHttpClient (which, without the global socks property, would go direct).
        single<OkHttpClient> { get<HttpClientFactory>().createClient() }
        factoryOf(::TemplateService)
        factoryOf(::InstallTemplateResolver)
        factoryOf(::KitProcessEnvironment)
        factoryOf(::NodeCommandFanOut)
        factoryOf(::WorkloadStepExecutor)
        factory<KitHookExecutor> { DefaultKitHookExecutor(get(), get(), get(), get(), get()) }
        factory { KitWorkloadProbe(get(), get()) }
        single { KitEndpointHost.of { get<K8sReadOperations>() } }
        single<KitEndpointResolver> { DefaultKitEndpointResolver(get()) }
        single { KitRefVars(get(), get(), get()) }
        factoryOf(::DefaultOtelSyncService) bind OtelSyncService::class
        factory { ConfigChangeReport(get<K8sNamespaceOperations>(), get()) }
        // The file and directory operations over whichever ObjectStore adapter is bound
        single { ObjectStoreFiles(get<ObjectStore>(), get<EventBus>()) }
        factory { TenantDirectory(get()) }
        factory<DocumentService> { DefaultDocumentService(get()) }
        factoryOf(::DefaultObservabilityStackService) bind ObservabilityStackService::class
        factoryOf(::DefaultMetricsRegistryService) bind MetricsRegistryService::class
        factory<GrafanaAnnotationBackupService> {
            DefaultGrafanaAnnotationBackupService(get(), get(), get())
        }
        // The pre-teardown save `down` runs: annotation mirror and collector stop, then
        // the Loki and Mimir flushes, the Tempo drain, the profiles report and the annotations backup
        // in parallel.
        factory<BackendWorkloads> { K8sBackendWorkloads(get()) }
        factory<TelemetrySenders> { K8sTelemetrySenders(get()) }
        factory { LokiTailFlush(get(), get()) }
        factory { MimirTailFlush(get(), get()) }
        factory { TempoTailFlush(get(), get()) }
        factory<TeardownFlushService> {
            DefaultTeardownFlushService
                .builder()
                .lokiFlush(get<LokiTailFlush>())
                .mimirFlush(get<MimirTailFlush>())
                .tempoDrain(get<TempoTailFlush>())
                .telemetrySenders(get())
                .annotationMirror(get())
                .annotationBackupService(get())
                .eventBus(get())
                .build()
        }
        factory<TeardownBackupService> { DefaultTeardownBackupService(get(), get()) }
        factory { TailnetCleanup(get(), get(), get()) }
        factory { TeardownPlanner(get()) }
        singleOf(::DefaultObservabilityHttp) bind ObservabilityHttp::class
        singleOf(::DefaultLokiQueryService) bind LokiQueryService::class
        singleOf(::DefaultMimirQueryService) bind MimirQueryService::class
        singleOf(::TempoTraceQueryService) bind TraceQueryService::class
        singleOf(::PyroscopeProfileQueryService) bind ProfileQueryService::class
        singleOf(::MimirSpanMetricsReader) bind SpanMetricsReader::class
        factoryOf(::DurationSortSearch)
        factoryOf(::SidecarManifestBuilder)
        factoryOf(::DefaultSidecarService) bind SidecarService::class

        // Explicit single (not singleOf) so the jobPollInterval constructor default applies
        // instead of Koin trying to resolve a Duration binding.
        single<StressJobService> { DefaultStressJobService(get(), get(), get(), get()) }
        // Explicit single (not singleOf) so the maxConcurrency constructor default applies
        // instead of Koin trying to resolve an Int binding.
        single { HostOperationsService(get()) }

        // Builds a Cassandra branch checkout on this machine
        singleOf(::CassandraBuildService)

        // The profile's published Cassandra builds, stored in the account bucket
        single {
            CassandraBuildCatalog(
                get<ObjectStoreFiles>(),
                get<AwsS3BucketService>(),
            )
        }

        // The Cassandra version sources and the resolver that turns a name into one install
        single<VersionSources> {
            val context = get<Context>()
            DefaultVersionSources(
                profileDir = context.profileDir,
                profileBuildDir = context.cassandraVersionsExtra,
                catalog = get(),
                objectStore = get(),
                bucketService = get(),
            )
        }
        single { CassandraVersionResolver(get()) }
        // The one install path of cassandra install, cassandra use and the node restorer
        single { CassandraInstaller(get(), get(), get(), get()) }
        single { CassandraNodeRestorer(get(), get(), get()) }
        single { AxonOpsAgents(get(), get(), get()) }

        // Kit command scanner — discovers @KitCommand-annotated classes across all JARs
        singleOf(::DefaultKitCommandScanner) bind KitCommandScanner::class

        // Help topic discovery — scans packaged markdown resources for the `help` command
        single<HelpTopicService> { DefaultHelpTopicService() }

        // Kit source registry — persists additional kit parent directories in kit-sources.yaml
        singleOf(::KitSourcesProvider)

        // Kit discovery — the single source of truth for which workspace directories are kits
        singleOf(::WorkspaceKitScanner)

        // Cluster configuration service for writing config files
        factoryOf(::DefaultClusterConfigurationService) bind ClusterConfigurationService::class

        // Cluster provisioning service for parallel instance creation
        single<ClusterProvisioningService> {
            DefaultClusterProvisioningService(
                get<EC2InstanceService>(),
                get<EMRProvisioningService>(),
                get<OpenSearchService>(),
                get<AccountIdentity>(),
                get<EventBus>(),
            )
        }

        // K3s cluster orchestration service
        single<K3sClusterService> {
            DefaultK3sClusterService(
                get<K3sService>(),
                get<K3sAgentService>(),
                get<EventBus>(),
                get<ClusterBackupService>(),
            )
        }

        // `up`'s per-node bring-up (design D12): the K3s steps over SSH and fabric8, and the EC2
        // instance tracker and fleet. Each `up` gets a new tracker from the factory lambda.
        single<ControlPlaneConnector> { Fabric8ControlPlaneConnector(get()) }
        factory {
            K3sBringUpSteps(
                get<RemoteOperationsService>(),
                get<NodeSetupService>(),
                get<CiliumNodeImageCheck>(),
                get<RegistryService>(),
                get<K3sClusterService>(),
                ControlPlaneTools(get<K8sManifestOperations>(), get<CiliumService>(), get<ControlPlaneConnector>()),
            )
        }

        // Cluster backup service for S3 backup/restore of cluster configuration files
        single<ClusterBackupService> {
            DefaultClusterBackupService(
                get<ObjectStoreFiles>(),
                get<EventBus>(),
            )
        }

        // The one owner of the workspace binding rule
        single { WorkspaceBinding(get<EventBus>(), get<WorkspaceLocalStateFile>(), get<ClusterStateManager>(), get<SavedProfiles>()) }

        // The restore's binding steps, for the active profile, with its location read at each call
        single {
            RestoreBinding(get<WorkspaceBinding>(), get<ProfileFileCheck>(), get<EventBus>(), get<Context>().activeProfile) {
                get<ProfileAccess>().activeLocation()
            }
        }

        // Refuses a command whose workspace belongs to another profile or location
        single {
            WorkspaceTargetCheck(
                get<ClusterStateManager>(),
                get<ProfileStore>(),
                get<ProfileAccess>(),
                get<EventBus>(),
                get<ProfileFileCheck>(),
                get<WorkspaceBinding>(),
            ) { get<Context>().activeProfile }
        }

        // The VPC restore: the S3 bucket from the VPC's tags, then the backed-up state and files
        single<VpcRestoreService> {
            DefaultVpcRestoreService(
                get<VpcService>(),
                get<ClusterBackupService>(),
                get<ClusterStateManager>(),
                get<EventBus>(),
                get<ClusterConfigurationService>(),
                get<ClusterStateFormat>(),
                get<RestoreBinding>(),
            )
        }

        // The restore from EASY_DB_LAB_RESTORE_VPC. The Lazy builds the restore service only when the
        // variable is set, which keeps the AWS chain off the startup path (profile setup with no
        // profile.yaml).
        single { EnvVpcRestore(get<ProcessEnvironment>(), lazy { get<VpcRestoreService>() }) }

        // The real process exit for the command gates. Bound here and not in commandLifecycleModule,
        // so a test graph that loads that module keeps its own exit, which throws.
        single { ProcessExit { exitProcess(it) } }

        // Resolves the developer's public IP for scoping security-group SSH ingress to a /32
        single<ExternalIpService> { DefaultExternalIpService() }

        // Reports a failed command as one event; getAll() collects every provider's error handler
        single { CommandFailureReporter(get(), getAll()) }

        // Command executor for scheduling and executing commands with full lifecycle. The reporter is
        // lazy so the provider error handlers stay off the startup path.
        single<CommandExecutor> {
            DefaultCommandExecutor(
                get<Context>(),
                get<ResourceManager>(),
                get<CommandGates>(),
                get<PostSuccessHooks>(),
                get<ProxyPreflight>(),
                get<EnvVpcRestore>(),
                lazy { get<CommandFailureReporter>() },
            )
        }
    }
