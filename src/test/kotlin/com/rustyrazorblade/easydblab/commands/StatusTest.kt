package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.AwsSdkStubs
import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Version
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.InfrastructureStatus
import com.rustyrazorblade.easydblab.configuration.NodeState
import com.rustyrazorblade.easydblab.configuration.OpenSearchClusterState
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.SparkClusterState
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import com.rustyrazorblade.easydblab.onAws
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.providers.aws.EMRClusterStatus
import com.rustyrazorblade.easydblab.providers.aws.InstanceDetails
import com.rustyrazorblade.easydblab.providers.aws.SecurityGroupDetails
import com.rustyrazorblade.easydblab.providers.aws.SecurityGroupRuleInfo
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.providers.docker.DockerClientProvider
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.proxy.DefaultProxyAvailability
import com.rustyrazorblade.easydblab.proxy.EnvScriptWriter
import com.rustyrazorblade.easydblab.proxy.ProxyAvailability
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.proxy.WorkspaceShellTools
import com.rustyrazorblade.easydblab.server.ClusterStatusCollector
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.KitEndpointHost
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider
import com.rustyrazorblade.easydblab.services.RequirementCheckDeps
import com.rustyrazorblade.easydblab.services.StressJobService
import com.rustyrazorblade.easydblab.services.WorkspaceKitScanner
import com.rustyrazorblade.easydblab.services.WorkspaceTargetCheck
import com.rustyrazorblade.easydblab.services.aws.EC2InstanceService
import com.rustyrazorblade.easydblab.services.aws.EMRService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.time.Duration
import java.time.Instant

class StatusTest : BaseKoinTest() {
    private val mockClusterStateManager: ClusterStateManager = mock()
    private val mockEc2InstanceService: EC2InstanceService = mock()
    private val mockVpcService: VpcService = mock()
    private val mockSocksProxyService: SocksProxyService = mock()
    private val mockRemoteOperationsService: RemoteOperationsService = mock()
    private val mockEmrService: EMRService = mock()
    private val mockStressJobService: StressJobService = mock()
    private lateinit var outputHandler: BufferedOutputHandler
    private lateinit var proxyAvailability: ProxyAvailability
    private val stdout = ByteArrayOutputStream()
    private val originalOut = System.out

    @BeforeEach
    fun captureStdout() {
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler
        proxyAvailability = getKoin().get()
        System.setOut(PrintStream(stdout))
    }

    @AfterEach
    fun restoreStdout() {
        System.setOut(originalOut)
        stdout.reset()
    }

    private fun capturedOutput() = stdout.toString()

    private val testHosts =
        mapOf(
            ServerType.Database to
                listOf(
                    ClusterHost(
                        publicIp = "54.1.2.3",
                        privateIp = "10.0.1.100",
                        alias = "db0",
                        availabilityZone = "us-west-2a",
                        instanceId = "i-db0",
                    ),
                    ClusterHost(
                        publicIp = "54.1.2.4",
                        privateIp = "10.0.1.101",
                        alias = "db1",
                        availabilityZone = "us-west-2b",
                        instanceId = "i-db1",
                    ),
                ),
            ServerType.Stress to
                listOf(
                    ClusterHost(
                        publicIp = "54.2.3.4",
                        privateIp = "10.0.2.100",
                        alias = "app0",
                        availabilityZone = "us-west-2a",
                        instanceId = "i-app0",
                    ),
                ),
            ServerType.Control to
                listOf(
                    ClusterHost(
                        publicIp = "54.3.4.5",
                        privateIp = "10.0.3.100",
                        alias = "control0",
                        availabilityZone = "us-west-2a",
                        instanceId = "i-control0",
                    ),
                ),
        )

    private val testInfrastructure =
        InfrastructureState(
            vpcId = "vpc-12345",
            internetGatewayId = "igw-12345",
            subnetIds = listOf("subnet-a", "subnet-b", "subnet-c"),
            routeTableId = "rtb-12345",
            securityGroupId = "sg-12345",
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<ClusterStateManager> { mockClusterStateManager }
                single<EC2InstanceService> { mockEc2InstanceService }
                single<VpcService> { mockVpcService }
                single<SocksProxyService> { mockSocksProxyService }
                single<RemoteOperationsService> { mockRemoteOperationsService }
                single<EMRService> { mockEmrService }
                single<StressJobService> { mockStressJobService }
                single<ProxyAvailability> { DefaultProxyAvailability() }
                single { CommandFailureReporter(get(), emptyList()) }
                // Real instance: the scanner only reads the filesystem, so faking it would
                // hide the very rule these tests exercise.
                single { WorkspaceKitScanner(get()) }
                factory { ClusterStatusCollector() }
                // The real S3 adapter (over the mocked S3 client) renders the status paths
                single { AwsSdkStubs.S3.objectStore(getKoin()) }
                single {
                    KitEndpointHost { selector, namespace ->
                        podQueries += selector to namespace
                        Result.success(listOf(webPodOnDb1))
                    }
                }
            },
        )

    /** Every (selector, namespace) a kit endpoint lookup asked the cluster for. */
    private val podQueries = mutableListOf<Pair<String, String>>()

    private val webPodOnDb1 =
        KubernetesPod(
            namespace = "default",
            name = "web-0",
            status = "Running",
            ready = "1/1",
            restarts = 0,
            age = Duration.ofMinutes(1),
            hostIp = "10.0.1.101",
        )

    @Test
    fun `execute displays message when cluster state does not exist`() {
        whenever(mockClusterStateManager.exists()).thenReturn(false)
        Status().execute()
        // NoClusterState is still an event
        assertThat(outputHandler.messages.joinToString("\n")).contains("Cluster state does not exist")
    }

    @Test
    fun `execute displays cluster section`() {
        setupBasicClusterState()
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== CLUSTER STATUS ===")
        assertThat(output).contains("Cluster ID: test-123")
        assertThat(output).contains("Name: test-cluster")
        assertThat(output).contains("Infrastructure: UP")
    }

    @Test
    fun `execute displays nodes section with instance states`() {
        setupBasicClusterState()
        setupInstanceStates()
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== NODES ===")
        assertThat(output).contains("DATABASE NODES")
        assertThat(output).contains("db0")
        assertThat(output).contains("i-db0")
        assertThat(output).contains("RUNNING")
    }

    @Test
    fun `execute displays networking section`() {
        setupBasicClusterState()
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== NETWORKING ===")
        assertThat(output).contains("vpc-12345")
        assertThat(output).contains("igw-12345")
        assertThat(output).contains("subnet-a")
    }

    @Test
    fun `execute displays security group section`() {
        setupBasicClusterState()
        setupSecurityGroup()
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== SECURITY GROUP ===")
        assertThat(output).contains("sg-12345")
        assertThat(output).contains("Inbound Rules")
        assertThat(output).contains("tcp")
        assertThat(output).contains("22")
    }

    @Test
    fun `execute handles missing infrastructure gracefully`() {
        val clusterState =
            ClusterState(
                name = "test-cluster",
                clusterId = "test-123",
                hosts = testHosts,
                infrastructureStatus = InfrastructureStatus.UP,
                default = NodeState(version = "5.0"),
            ).onAws(network = null)
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(clusterState)
        Status().execute()
        // NoInfrastructureData is still an event
        assertThat(outputHandler.messages.joinToString("\n")).contains("(no infrastructure data)")
    }

    @Test
    fun `execute handles empty hosts gracefully`() {
        val clusterState =
            ClusterState(
                name = "test-cluster",
                clusterId = "test-123",
                hosts = emptyMap(),
                infrastructureStatus = InfrastructureStatus.UP,
                default = NodeState(version = "5.0"),
            ).onAws(network = testInfrastructure)
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(clusterState)
        Status().execute()
        assertThat(capturedOutput()).contains("=== CLUSTER STATUS ===")
    }

    @Test
    fun `execute displays cassandra version section with cached version when nodes unavailable`() {
        val clusterState =
            ClusterState(
                name = "test-cluster",
                clusterId = "test-123",
                hosts = testHosts,
                infrastructureStatus = InfrastructureStatus.UP,
                default = NodeState(version = "5.0.2"),
            ).onAws(network = testInfrastructure)
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(clusterState)
        whenever(mockRemoteOperationsService.getRemoteVersion(any(), any()))
            .thenThrow(RuntimeException("Connection refused"))
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== CASSANDRA VERSION ===")
        assertThat(output).contains("5.0.2")
        assertThat(output).contains("cached")
    }

    @Test
    fun `execute displays spark cluster section with live state`() {
        setupBasicClusterStateWithEmr()
        whenever(mockEmrService.getClusterStatus("j-TESTABC123"))
            .thenReturn(EMRClusterStatus("j-TESTABC123", "WAITING", null))
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== SPARK CLUSTER ===")
        assertThat(output).contains("j-TESTABC123")
        assertThat(output).contains("test-spark-cluster")
        assertThat(output).contains("WAITING")
    }

    @Test
    fun `execute displays spark cluster section with cached state when EMR unavailable`() {
        setupBasicClusterStateWithEmr()
        whenever(mockEmrService.getClusterStatus("j-TESTABC123"))
            .thenThrow(RuntimeException("EMR service unavailable"))
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== SPARK CLUSTER ===")
        assertThat(output).contains("j-TESTABC123")
        assertThat(output).contains("RUNNING")
    }

    @Test
    fun `execute handles missing spark cluster gracefully`() {
        setupBasicClusterState()
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== SPARK CLUSTER ===")
        assertThat(output).contains("(no Spark cluster configured)")
    }

    @Test
    fun `execute displays S3 bucket section`() {
        setupBasicClusterStateWithS3Bucket("test-bucket-123")
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== S3 BUCKET ===")
        assertThat(output).contains("test-bucket-123")
        assertThat(output).contains("spark")
        assertThat(output).contains("cassandra")
    }

    @Test
    fun `execute shows the observability store of the cluster's tenant`() {
        setupBasicClusterStateWithS3Bucket("test-bucket-123")
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("Tenant:    default")
        assertThat(output).contains("s3://test-bucket-123/tempo")
        assertThat(output).contains("s3://test-bucket-123/pyroscope")
        assertThat(output).contains("s3://test-bucket-123/mimir/default")
        assertThat(output).contains("s3://test-bucket-123/loki")
        assertThat(output).doesNotContain("observability").doesNotContain("loki/default")
        assertThat(output).contains("s3://test-bucket-123/grafana/annotations/default")
    }

    @Test
    fun `execute handles missing S3 bucket gracefully`() {
        setupBasicClusterState()
        Status().execute()
        val output = capturedOutput()
        assertThat(output).contains("=== S3 BUCKET ===")
        assertThat(output).contains("(no S3 bucket configured)")
    }

    // ========== KITS SECTION ==========
    //
    // `kit.yaml` is the sole marker of an installed kit. A `bin/` directory holding an
    // executable proves nothing — Cassandra checkouts and virtualenvs have one — so the
    // section must list the descriptor-bearing directory and nothing else.

    @Test
    fun `execute lists only directories holding a kit descriptor under KITS`() {
        setupBasicClusterState()
        createWorkspaceDir("clickhouse").also { File(it, Constants.Kit.CONFIG_FILE).writeText("name: clickhouse\n") }
        createExecutableBinScript("trunk", "cassandra")

        Status().execute()

        val output = capturedOutput()
        assertThat(output).contains("=== KITS ===")
        // The rendered kit line, not a bare substring: "ClickHouse" also appears in the
        // S3 bucket section, so a loose match would pass without a kits listing.
        assertThat(output).contains("○ clickhouse")
        assertThat(output).doesNotContain("trunk")
    }

    // A running kit's endpoints come from its own kit.yaml (the NodePorts its Service exposes),
    // and only a kit recorded as running shows them. The packaged clickhouse kit.yaml is used so
    // the test pins the real ports, not a copy of them.

    @Test
    fun `execute lists a running kit's declared NodePort endpoints under its KITS line`() {
        setupBasicClusterState(runningKits = setOf("clickhouse"))
        installPackagedKit("clickhouse")

        Status().execute()

        val output = capturedOutput()
        assertThat(output).contains("✓ clickhouse")
        assertThat(output).contains("http://10.0.1.100:30123", "http://10.0.1.101:30123", "10.0.1.100:30900")
        assertThat(output).doesNotContain(":8123", ":9000")
    }

    @Test
    fun `a stopped kit prints no endpoints`() {
        // A bucket, because a present kubeconfig also renders the S3 Manager section.
        setupBasicClusterStateWithS3Bucket("test-bucket")
        installPackagedKit("clickhouse")
        File(context.workingDirectory, Constants.K3s.LOCAL_KUBECONFIG).writeText("")

        Status().execute()

        val output = capturedOutput()
        assertThat(output).contains("○ clickhouse")
        assertThat(output).doesNotContain("30123", "8123", "Play UI")
    }

    // A running kit whose kit.yaml cannot be read has endpoints nobody can list. Status says so
    // under the kit, rather than showing a running kit with no endpoints and no reason, and goes on.

    @Test
    fun `a running kit with an unreadable kit descriptor says its endpoints are unavailable`() {
        setupBasicClusterState(runningKits = setOf("broken"))
        File(createWorkspaceDir("broken"), Constants.Kit.CONFIG_FILE).writeText("name: [broken\nendpoints: {")

        Status().execute()

        val output = capturedOutput()
        assertThat(output).contains("  ✓ broken\n    (endpoints unavailable: cannot read ${Constants.Kit.CONFIG_FILE})")
        assertThat(output.substringAfter("=== KITS ===")).contains("=== CASSANDRA VERSION ===")
    }

    // An endpoint served by one pod (#1224) is shown only at the node that runs its pod. With the
    // proxy down the cluster API is never asked: the endpoint is unavailable with the proxy failure,
    // and the NodePort endpoints, read from the cluster state, still show.

    @Test
    fun `a running kit's one-pod endpoint is shown only at the node that runs its pod`() {
        setupBasicClusterState(runningKits = setOf("web"))
        File(createWorkspaceDir("web"), Constants.Kit.CONFIG_FILE).writeText(ONE_POD_KIT)

        Status().execute()

        val kits = capturedOutput().substringAfter("=== KITS ===").substringBefore("=== CASSANDRA VERSION ===")
        assertThat(kits).contains("10.0.1.101:8080", "10.0.1.100:30080").doesNotContain("10.0.1.100:8080")
        assertThat(podQueries).containsExactly("app=web" to "default")
    }

    @Test
    fun `with the proxy down a one-pod endpoint is unavailable with the proxy failure and no pod is asked for`() {
        setupBasicClusterState(runningKits = setOf("web"))
        File(createWorkspaceDir("web"), Constants.Kit.CONFIG_FILE).writeText(ONE_POD_KIT)
        proxyAvailability.recordFailure(
            RuntimeException("port never began accepting connections. See socks5-proxy.log.\nssh reported:\nConnection refused"),
        )

        assertThatThrownBy { Status().execute() }.isInstanceOf(StatusDegradedException::class.java)

        // The kit line carries only the failure's first line, which names the log; the ssh
        // transcript is in the log, not repeated once per kit.
        val kits = capturedOutput().substringAfter("=== KITS ===").substringBefore("=== CASSANDRA VERSION ===")
        assertThat(kits)
            .contains(
                "(endpoints unavailable: ui: SOCKS proxy could not be established: " +
                    "port never began accepting connections. See socks5-proxy.log.; run 'web status')",
                "10.0.1.100:30080",
            ).doesNotContain(":8080", "ssh reported", "Connection refused")
        assertThat(podQueries).isEmpty()
    }

    private fun installPackagedKit(name: String) {
        val kitYaml =
            checkNotNull(javaClass.getResource("/com/rustyrazorblade/easydblab/kits/$name/${Constants.Kit.CONFIG_FILE}")) {
                "packaged kit $name not found"
            }.readText()
        File(createWorkspaceDir(name), Constants.Kit.CONFIG_FILE).writeText(kitYaml)
    }

    @Test
    fun `execute omits the KITS section when only bin-holding directories exist`() {
        setupBasicClusterState()
        createExecutableBinScript("trunk", "cassandra")

        Status().execute()

        assertThat(capturedOutput()).doesNotContain("=== KITS ===")
    }

    private fun createWorkspaceDir(name: String): File = File(context.workingDirectory, name).also { it.mkdirs() }

    private fun createExecutableBinScript(
        dirName: String,
        scriptName: String,
    ): File {
        val bin = File(createWorkspaceDir(dirName), "bin").also { it.mkdirs() }
        return File(bin, scriptName).also {
            it.writeText("#!/bin/bash\n")
            it.setExecutable(true)
        }
    }

    // ========== DEGRADED STATUS (PROXY FAILURE) TESTS ==========
    //
    // `status` is the single command permitted to degrade rather than abort when the SOCKS
    // proxy cannot be established (see openspec/changes/up-fail-fast/design.md, decision D9).
    // These tests simulate that by recording a failure directly on ProxyAvailability — exactly
    // what DefaultCommandExecutor.checkRequirements() does for a command whose @RequiresProxy
    // sets tolerateFailure = true, before Status.execute() ever runs.

    @Test
    fun `execute still reports EC2 instance and VPC networking state when the proxy cannot be established`() {
        setupBasicClusterState()
        setupInstanceStates()
        proxyAvailability.recordFailure(RuntimeException("port never began accepting connections — see socks5-proxy.log"))

        assertThatThrownBy { Status().execute() }.isInstanceOf(StatusDegradedException::class.java)

        val output = capturedOutput()
        assertThat(output).contains("=== NODES ===")
        assertThat(output).contains("db0")
        assertThat(output).contains("=== NETWORKING ===")
        assertThat(output).contains("vpc-12345")
    }

    @Test
    fun `execute marks only the tunnel-dependent sections unavailable, citing the proxy failure`() {
        setupBasicClusterState()
        setupInstanceStates()
        proxyAvailability.recordFailure(RuntimeException("port never began accepting connections — see socks5-proxy.log"))

        assertThatThrownBy { Status().execute() }.isInstanceOf(StatusDegradedException::class.java)

        val events = outputHandler.messages.joinToString("\n")
        // The one section sourced from the private Kubernetes API (Fabric8) is unavailable...
        assertThat(events).contains("STRESS JOBS")
        // ...stating the proxy failure as its reason, not merely "unavailable".
        val reasonOccurrences = events.split("port never began accepting connections").size - 1
        assertThat(reasonOccurrences).isEqualTo(1)
        // The database version is sourced over SSH, which never traverses the tunnel, so it is
        // NOT marked unavailable even though the proxy is down.
        assertThat(events).doesNotContain("DATABASE VERSION")
    }

    @Test
    fun `execute still reports the database version over SSH when the proxy cannot be established`() {
        setupBasicClusterState()
        setupInstanceStates()
        // SSH does not go through the SOCKS tunnel, so a live version is still reachable.
        whenever(mockRemoteOperationsService.getRemoteVersion(any(), any()))
            .thenReturn(Version.fromString("5.0.2"))
        proxyAvailability.recordFailure(RuntimeException("port never began accepting connections — see socks5-proxy.log"))

        assertThatThrownBy { Status().execute() }.isInstanceOf(StatusDegradedException::class.java)

        val output = capturedOutput()
        // The section a proxy failure previously (wrongly) suppressed now renders over SSH.
        assertThat(output).contains("=== CASSANDRA VERSION ===")
        assertThat(output).contains("Version (live): 5.0.2")
    }

    @Test
    fun `execute does not abort before rendering the sections it can observe when the proxy cannot be established`() {
        setupBasicClusterState()
        setupInstanceStates()
        proxyAvailability.recordFailure(RuntimeException("port never began accepting connections — see socks5-proxy.log"))

        // The degraded report (cluster/nodes/networking + unavailable markers) must have been
        // fully rendered before execute() throws to signal the non-zero exit code.
        assertThatThrownBy { Status().execute() }.isInstanceOf(StatusDegradedException::class.java)

        assertThat(capturedOutput()).contains("=== CLUSTER STATUS ===", "=== NODES ===", "=== NETWORKING ===")
    }

    @Test
    fun `execute exits non-zero via the command executor when status degrades due to a proxy failure`() {
        setupBasicClusterState()
        setupInstanceStates()
        WorkspaceLocalStateFile(context.workingDirectory).bind(context.activeProfile.name)
        val mockSocksProxyService: SocksProxyService = mock()
        whenever(mockSocksProxyService.ensureRunning(any()))
            .thenThrow(RuntimeException("port never began accepting connections — see socks5-proxy.log"))

        // When - status is run through the real executor, exactly as it would be from the CLI
        val exitCode = executorWith(mockSocksProxyService).execute { Status() }

        // Then - a partial report must never be read by a script as a healthy cluster
        assertThat(exitCode).isNotEqualTo(0)
    }

    /**
     * A workspace bound to another profile refuses `status`, naming both profiles and no `clean`,
     * because the directory holds a cluster.
     *
     * Control: return early from `WorkspaceTargetCheck.verify` before `requireBoundTo`; the refusal text
     * is absent.
     */
    @Test
    fun `status in a workspace bound to another profile is refused`() {
        setupBasicClusterState()
        WorkspaceLocalStateFile(context.workingDirectory).bind("lab")

        val exitCode = executorWith(mock()).execute { Status() }

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(outputHandler.errors.joinToString("\n") { it.first })
            .contains("bound to profile 'lab'", "'${context.activeProfile.name}'")
            .doesNotContain("clean")
    }

    /** The real executor over this test's state manager and the Koin workspace binding. */
    private fun executorWith(socksProxyService: SocksProxyService): CommandExecutor =
        DefaultCommandExecutor(
            context = context,
            clusterStateManager = mockClusterStateManager,
            requirementCheckDeps =
                RequirementCheckDeps(
                    profileStore = getKoin().get<ProfileStore>(),
                    dockerClientProvider = mock<DockerClientProvider>(),
                    workspaceTarget =
                        WorkspaceTargetCheck(
                            mockClusterStateManager,
                            getKoin().get<ProfileStore>(),
                            getKoin().get(),
                            getKoin().get(),
                            getKoin().get(),
                            getKoin().get(),
                        ) { context.activeProfile },
                    savedProfiles = getKoin().get(),
                    binding = getKoin().get(),
                ),
            resourceManager = mock<ResourceManager>(),
            eventBus = getKoin().get(),
            proxyPreflight =
                ProxyPreflight(
                    mockClusterStateManager,
                    socksProxyService,
                    WorkspaceShellTools(ToolWrapperInstaller(), EnvScriptWriter(DirectSshRoute(22))),
                    context.workingDirectory,
                ),
            proxyAvailability = proxyAvailability,
            profileSetupProvider = ProfileSetupCommandProvider { error("profile setup must not run here") },
        )

    // ========== PARTIAL FAILURES ==========

    @Test
    fun `execute says why a security group could not be fetched`() {
        setupBasicClusterState()
        whenever(mockVpcService.describeSecurityGroup("sg-12345")).thenThrow(RuntimeException("UnauthorizedOperation"))

        Status().execute()

        assertThat(outputHandler.messages.joinToString("\n"))
            .contains("Security Group: sg-12345 (unable to fetch details: UnauthorizedOperation)")
    }

    @Test
    fun `execute shows an OpenSearch endpoint with https`() {
        val state =
            ClusterState(
                name = "test-cluster",
                clusterId = "test-123",
                hosts = testHosts,
                default = NodeState(version = "5.0"),
            ).onAws(
                network = testInfrastructure,
                openSearchDomain = OpenSearchClusterState("dom", "id-1", endpoint = "search.example.com", state = "Creating"),
            )
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(state)

        Status().execute()

        assertThat(capturedOutput()).contains("Domain:     dom (id-1)", "Endpoint:   https://search.example.com")
    }

    @Test
    fun `execute reports stress jobs that cannot be listed with the reason`() {
        setupBasicClusterState()
        File(context.workingDirectory, Constants.K3s.LOCAL_KUBECONFIG).writeText("")
        whenever(mockStressJobService.listJobs()).thenReturn(Result.failure(IllegalStateException("api down")))

        Status().execute()

        assertThat(outputHandler.messages.joinToString("\n")).contains("(unable to list stress jobs: api down)")
    }

    private fun setupBasicClusterStateWithEmr() {
        val clusterState =
            ClusterState(
                name = "test-cluster",
                clusterId = "test-123",
                hosts = testHosts,
                infrastructureStatus = InfrastructureStatus.UP,
                createdAt = Instant.parse("2024-01-15T10:00:00Z"),
                default = NodeState(version = "5.0"),
            ).onAws(
                network = testInfrastructure,
                emrCluster =
                    SparkClusterState(
                        clusterId = "j-TESTABC123",
                        clusterName = "test-spark-cluster",
                        masterPublicDns = "ec2-54-1-2-3.compute-1.amazonaws.com",
                        state = "RUNNING",
                    ),
            )
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(clusterState)
    }

    private fun setupBasicClusterState(runningKits: Set<String> = emptySet()) {
        val clusterState =
            ClusterState(
                name = "test-cluster",
                clusterId = "test-123",
                hosts = testHosts,
                infrastructureStatus = InfrastructureStatus.UP,
                createdAt = Instant.parse("2024-01-15T10:00:00Z"),
                default = NodeState(version = "5.0"),
            ).onAws(network = testInfrastructure).also { it.runningKits = runningKits }
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(clusterState)
    }

    private fun setupBasicClusterStateWithS3Bucket(bucketName: String) {
        val clusterState =
            ClusterState(
                name = "test-cluster",
                clusterId = "test-123",
                hosts = testHosts,
                infrastructureStatus = InfrastructureStatus.UP,
                createdAt = Instant.parse("2024-01-15T10:00:00Z"),
                default = NodeState(version = "5.0"),
                s3Bucket = bucketName,
            ).onAws(network = testInfrastructure)
        whenever(mockClusterStateManager.exists()).thenReturn(true)
        whenever(mockClusterStateManager.load()).thenReturn(clusterState)
    }

    private fun setupInstanceStates() {
        val instanceDetails =
            listOf(
                InstanceDetails(
                    instanceId = "i-db0",
                    state = "running",
                    publicIp = "54.1.2.3",
                    privateIp = "10.0.1.100",
                    availabilityZone = "us-west-2a",
                    instanceType = "r3.2xlarge",
                ),
                InstanceDetails(
                    instanceId = "i-db1",
                    state = "running",
                    publicIp = "54.1.2.4",
                    privateIp = "10.0.1.101",
                    availabilityZone = "us-west-2b",
                    instanceType = "r3.2xlarge",
                ),
                InstanceDetails(
                    instanceId = "i-app0",
                    state = "running",
                    publicIp = "54.2.3.4",
                    privateIp = "10.0.2.100",
                    availabilityZone = "us-west-2a",
                    instanceType = "m5.xlarge",
                ),
                InstanceDetails(
                    instanceId = "i-control0",
                    state = "running",
                    publicIp = "54.3.4.5",
                    privateIp = "10.0.3.100",
                    availabilityZone = "us-west-2a",
                    instanceType = "t3.medium",
                ),
            )
        whenever(mockEc2InstanceService.describeInstances(any())).thenReturn(instanceDetails)
    }

    private fun setupSecurityGroup() {
        val sgDetails =
            SecurityGroupDetails(
                securityGroupId = "sg-12345",
                name = "easy-db-lab-sg",
                description = "easy-db-lab security group",
                vpcId = "vpc-12345",
                inboundRules =
                    listOf(
                        SecurityGroupRuleInfo(
                            protocol = "tcp",
                            fromPort = 22,
                            toPort = 22,
                            cidrBlocks = listOf("0.0.0.0/0"),
                            description = "SSH access",
                        ),
                    ),
                outboundRules = emptyList(),
            )
        whenever(mockVpcService.describeSecurityGroup("sg-12345")).thenReturn(sgDetails)
    }

    private companion object {
        /** A kit with one endpoint served by one pod (`ui`) and one NodePort endpoint (`api`), on db nodes. */
        val ONE_POD_KIT =
            """
            name: web
            endpoints:
              - name: ui
                node-type: db
                port: 8080
                type: http
                pod-selector: app=${'$'}{KIT_NAME}
              - name: api
                node-type: db
                port: 30080
                type: http
            """.trimIndent()
    }
}
