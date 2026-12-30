package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.Version
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.CniMode
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.NetworkMode
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.Tailscale
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.network.TcpReachabilityProbe
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.NodeOutput
import com.rustyrazorblade.easydblab.output.NodeStream
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.providers.aws.AwsErrorHandler
import com.rustyrazorblade.easydblab.providers.aws.IngressAuthorization
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.proxy.EnvScriptWriter
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import com.rustyrazorblade.easydblab.proxy.SocksProxyState
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.proxy.WorkspaceShellTools
import com.rustyrazorblade.easydblab.services.CiliumInstallAnnotator
import com.rustyrazorblade.easydblab.services.CiliumNodeImageCheck
import com.rustyrazorblade.easydblab.services.CiliumService
import com.rustyrazorblade.easydblab.services.ClusterConfigurationService
import com.rustyrazorblade.easydblab.services.ClusterProvisioningService
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.DefaultCassandraProfilingService
import com.rustyrazorblade.easydblab.services.GrafanaClient
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.ImdsRegion
import com.rustyrazorblade.easydblab.services.K3sClusterService
import com.rustyrazorblade.easydblab.services.K3sServer
import com.rustyrazorblade.easydblab.services.K8sService
import com.rustyrazorblade.easydblab.services.K8sStorageOperations
import com.rustyrazorblade.easydblab.services.LocalSsmTooling
import com.rustyrazorblade.easydblab.services.LocalTailscaleClient
import com.rustyrazorblade.easydblab.services.LocalTailscaleState
import com.rustyrazorblade.easydblab.services.NodeSetupService
import com.rustyrazorblade.easydblab.services.NodeTuningFiles
import com.rustyrazorblade.easydblab.services.ObservabilityStackService
import com.rustyrazorblade.easydblab.services.PodNetworkSysctls
import com.rustyrazorblade.easydblab.services.PodNetworkTuning
import com.rustyrazorblade.easydblab.services.ProbeResult
import com.rustyrazorblade.easydblab.services.ProvisioningCallbacks
import com.rustyrazorblade.easydblab.services.ProvisioningPreflight
import com.rustyrazorblade.easydblab.services.ProvisioningResult
import com.rustyrazorblade.easydblab.services.RecordingAnnotationMirror
import com.rustyrazorblade.easydblab.services.RegistryService
import com.rustyrazorblade.easydblab.services.SsmToolFault
import com.rustyrazorblade.easydblab.services.aws.AMIResolver
import com.rustyrazorblade.easydblab.services.aws.AWSResourceSetupService
import com.rustyrazorblade.easydblab.services.aws.AccountBucketSetup
import com.rustyrazorblade.easydblab.services.aws.AccountCapacity
import com.rustyrazorblade.easydblab.services.aws.AwsS3BucketService
import com.rustyrazorblade.easydblab.services.aws.DefaultInstanceSpecFactory
import com.rustyrazorblade.easydblab.services.aws.EC2InstanceService
import com.rustyrazorblade.easydblab.services.aws.FakeAccountCapacity
import com.rustyrazorblade.easydblab.services.aws.InstanceSpecFactory
import com.rustyrazorblade.easydblab.services.aws.InstanceTypeCapabilities
import com.rustyrazorblade.easydblab.services.aws.LaunchCapacityPreflight
import com.rustyrazorblade.easydblab.services.aws.OpenSearchService
import com.rustyrazorblade.easydblab.services.bringup.BringUpHarness
import com.rustyrazorblade.easydblab.services.bringup.BringUpPortSet
import com.rustyrazorblade.easydblab.services.bringup.FakeControlPlane
import com.rustyrazorblade.easydblab.services.bringup.FakeInstanceFleet
import com.rustyrazorblade.easydblab.services.bringup.FakeInstanceTracker
import com.rustyrazorblade.easydblab.services.bringup.InstanceAddresses
import com.rustyrazorblade.easydblab.services.bringup.aws.Ec2BringUpPorts
import com.rustyrazorblade.easydblab.services.bringup.k3s.ControlPlaneTools
import com.rustyrazorblade.easydblab.services.bringup.k3s.K3sBringUpSteps
import com.rustyrazorblade.easydblab.services.documents.DocumentService
import com.rustyrazorblade.easydblab.ssh.Response
import io.fabric8.kubernetes.api.model.HasMetadata
import org.junit.jupiter.api.BeforeEach
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.whenever
import java.io.File
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.Collections

/**
 * Shared fixture for the [Up] tests: the fully-wired "happy path" collaborators, the
 * [ClusterState] factories, and the [Up] constructor with the production pauses zeroed.
 *
 * [UpTest] drives the provisioning invariants and every fail-fast site through it; [UpCiliumTest]
 * drives the Cilium CNI branch (install on the server-ready hook, the Tailscale masquerade chain,
 * the deferred Grafana annotations). One fixture, two classes, so neither has to re-wire the
 * dozen mocks and a failure in one branch reads in its own file.
 */
open class UpTestFixture : BaseKoinTest() {
    protected companion object {
        /** The local port the fake SOCKS proxy service reports for every tunnel `up` asks for. */
        const val TUNNEL_PORT = 41234

        /** The account bucket's region, which `up` records; not the profile's, so the test tells them apart. */
        const val ACCOUNT_BUCKET_REGION = "ap-south-1"

        /** Another local port, for a tunnel that replaced the one on [TUNNEL_PORT]. */
        const val OTHER_TUNNEL_PORT = 45678

        /** The K3s server URL the mocked server start reports. */
        const val K3S_URL = "https://10.0.0.1:6443"
    }

    protected lateinit var clusterStateManager: ClusterStateManager
    protected lateinit var mockS3BucketService: AwsS3BucketService
    protected lateinit var mockVpcService: VpcService
    protected lateinit var mockEc2InstanceService: EC2InstanceService
    protected lateinit var mockAmiResolver: AMIResolver
    protected lateinit var mockClusterProvisioningService: ClusterProvisioningService
    protected lateinit var mockClusterConfigurationService: ClusterConfigurationService
    protected lateinit var mockK3sClusterService: K3sClusterService
    protected lateinit var mockCiliumService: CiliumService
    protected lateinit var mockGrafanaClient: GrafanaClient
    protected lateinit var mockK8sService: K8sService
    protected lateinit var mockCommandExecutor: CommandExecutor
    protected lateinit var mockObservabilityStackService: ObservabilityStackService
    protected lateinit var mockDocumentService: DocumentService
    protected lateinit var mockRegistryService: RegistryService

    /**
     * The bring-up's provider and control plane: the instances run and pass their checks at once,
     * every agent that joins registers and is Ready, and a replacement launches through [fleet].
     * The K3s steps between them are the real ones, over the fake SSH and the mocked services.
     */
    protected val tracker = FakeInstanceTracker { id -> InstanceAddresses(publicIps[id] ?: "pub-$id", null) }

    /** The public IP the fake provider reports for each instance ID; the fixture's hosts keep their own. */
    protected val publicIps: MutableMap<String, String> = Collections.synchronizedMap(mutableMapOf())
    protected val fleet = FakeInstanceFleet()
    protected val plane = FakeControlPlane()

    /** The account the pre-launch capacity checks see; roomy by default, a test narrows it. */
    protected lateinit var accountCapacity: FakeAccountCapacity
    protected lateinit var outputHandler: BufferedOutputHandler

    /** exit code returned by the fake CommandExecutor for a nested command, keyed by simple class name */
    protected val nestedCommandExitCodes = mutableMapOf<String, Int>()

    /** simple class names of every nested command routed through the fake CommandExecutor, in order */
    protected val invokedCommandNames = mutableListOf<String>()

    /** state the fake LocalTailscaleClient reports, and how many times `up` asked for it */
    protected var localTailscaleState: LocalTailscaleState = LocalTailscaleState.Connected
    protected var localTailscaleQueries = 0

    /** faults the fake LocalSsmTooling reports, and how many times `up` asked */
    protected var ssmToolFaults: List<SsmToolFault> = emptyList()
    protected var localSsmToolingQueries = 0

    /**
     * answer the fake TcpReachabilityProbe gives once [tailnetProbesBeforeReachable] earlier probes
     * have answered false, and every "host:port" it was asked about
     */
    protected var tailnetReachable = true
    protected var tailnetProbesBeforeReachable = 0
    protected val probedTargets = mutableListOf<String>()

    /**
     * when non-null, remoteOps.executeRemotely throws this for the given host alias, at most
     * [sshFailuresRemaining] times and then answers normally
     */
    protected var sshFailureAlias: String? = null
    protected var sshFailureException: Exception? = null
    protected var sshFailuresRemaining = Int.MAX_VALUE
    protected val sshCheckedAliases: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /**
     * when it returns an exception for a host and command, remoteOps.executeRemotely throws it; a
     * test fails one step of one instance this way, as a real node would
     */
    protected var remoteFault: (host: Host, command: String) -> Exception? = { _, _ -> null }

    /** every remote command run, as "<alias> <command>", in order */
    protected val remoteCommands: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** every file uploaded, as (remote path, content), in order */
    protected val uploads: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())

    /** The content of every upload whose remote path ends with [name], in order. */
    protected fun uploadsNamed(name: String): List<String> =
        synchronized(uploads) { uploads.toList() }.filter { it.first.endsWith(name) }.map { it.second }

    /** every remote command run with its output echoed to the console, in order */
    protected val echoedCommands: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Cilium node-fix paths the fake SSH reports missing, by host alias, and every alias asked */
    protected val missingCiliumFixes = mutableMapOf<String, List<String>>()
    protected val ciliumFixCheckedAliases: MutableList<String> = Collections.synchronizedList(mutableListOf())

    protected val testControlHost =
        ClusterHost(
            publicIp = "54.1.1.1",
            privateIp = "10.0.0.1",
            alias = "control0",
            availabilityZone = "us-west-2a",
            instanceId = "i-control0",
        )
    protected val testDbHost =
        ClusterHost(publicIp = "54.1.1.2", privateIp = "10.0.0.2", alias = "db0", availabilityZone = "us-west-2a", instanceId = "i-db0")
    protected val testAppHost =
        ClusterHost(publicIp = "54.1.1.3", privateIp = "10.0.0.3", alias = "app0", availabilityZone = "us-west-2a", instanceId = "i-app0")

    /**
     * The Grafana annotation path `up` uses for the Cilium install markers: a real
     * [CiliumInstallAnnotator] over a mocked [GrafanaClient], so the tests assert what
     * was posted, not merely that something was.
     */
    protected fun ciliumAnnotationModule(): Module =
        module {
            single { mock<GrafanaClient>().also { mockGrafanaClient = it } }
            single { CiliumInstallAnnotator(get(), RecordingAnnotationMirror()) }
        }

    override fun additionalTestModules(): List<Module> =
        listOf(
            ciliumAnnotationModule(),
            provisioningModule(),
            clusterModule(),
        )

    /** The AWS side of `up`: state, bucket, network, instances and the provisioning services. */
    private fun provisioningModule(): Module =
        module {
            single {
                // The real manager on the test workspace; the spy only reports each saved state to [recordSaves].
                spy(ClusterStateManager(context.workspaceFile(CLUSTER_STATE), awsStateFormat())).also { manager ->
                    doAnswer { invocation -> (invocation.callRealMethod() as ClusterState).also { onSave(it) } }
                        .whenever(manager)
                        .update(any())
                }
            }
            single<AwsS3BucketService> { mock<AwsS3BucketService>().also { mockS3BucketService = it } }
            single<OpenSearchService> { mock<OpenSearchService>() }
            single<VpcService> { mock<VpcService>().also { mockVpcService = it } }
            single<EC2InstanceService> { mock<EC2InstanceService>().also { mockEc2InstanceService = it } }
            single<HostOperationsService> { HostOperationsService(get()) }
            single<AMIResolver> { mock<AMIResolver>().also { mockAmiResolver = it } }
            single<InstanceSpecFactory> { DefaultInstanceSpecFactory() }
            single<ClusterProvisioningService> { mock<ClusterProvisioningService>().also { mockClusterProvisioningService = it } }
            single<ClusterConfigurationService> { mock<ClusterConfigurationService>().also { mockClusterConfigurationService = it } }
            single<K3sClusterService> { mock<K3sClusterService>().also { mockK3sClusterService = it } }
            single<CiliumService> { mock<CiliumService>().also { mockCiliumService = it } }
            single { CiliumNodeImageCheck(get()) }
            single { AWSResourceSetupService(get(), get(), get(), get(), AwsErrorHandler()) }
            single { ProvisioningPreflight(get(), get(), get(), get()) }
            single<AccountCapacity> { FakeAccountCapacity().also { accountCapacity = it } }
            single { LaunchCapacityPreflight(get(), get()) }
            single { AccountBucketSetup(get(), get(), get(), get(), bucketRegion = { ACCOUNT_BUCKET_REGION }) }
        }

    /** The cluster side of `up`: K8s, the nested commands, the stack, Tailscale and SSH. */
    private fun clusterModule(): Module =
        module {
            single<DocumentService> { mock<DocumentService>().also { mockDocumentService = it } }
            single<K8sService> { mock<K8sService>().also { mockK8sService = it } }
            single<K8sStorageOperations> { get<K8sService>() }
            // The real tuning step over the mocked manifests; the API server admits every pod tuned.
            single { PodNetworkTuning(get<K8sService>(), { ProbeResult.Admitted(PodNetworkSysctls.packaged()) }, get()) }
            single<RegistryService> { mock<RegistryService>().also { mockRegistryService = it } }
            single { NodeSetupService(get(), DefaultCassandraProfilingService(get()), NodeTuningFiles(), get()) }
            single { K3sBringUpSteps(get(), get(), get(), get(), get(), ControlPlaneTools(get<K8sService>(), get(), { _ -> plane })) }
            single<Ec2BringUpPorts> {
                val steps = get<K3sBringUpSteps>()
                Ec2BringUpPorts { request ->
                    BringUpPortSet(
                        tracker = tracker,
                        fleet = fleet,
                        nodeSteps = steps.nodeSteps(request.state),
                        controlSteps = steps.controlSteps(request.route, request.state, request.workspace),
                        state = request.state,
                    )
                }
            }
            // The real preflight the executor runs before `up`; a test calls ensureTunnel() to play the executor.
            single {
                ProxyPreflight(
                    get(),
                    get(),
                    WorkspaceShellTools(ToolWrapperInstaller(), EnvScriptWriter(DirectSshRoute(22))),
                    get<Context>().workingDirectory,
                )
            }
            single<SocksProxyService> {
                mock<SocksProxyService> {
                    on { ensureRunning(any()) } doAnswer { invocation ->
                        SocksProxyState(localPort = TUNNEL_PORT, gatewayHost = invocation.getArgument(0), startTime = Instant.EPOCH)
                    }
                }
            }
            single<CommandExecutor> { mock<CommandExecutor>().also { mockCommandExecutor = it } }
            single<ObservabilityStackService> {
                mock<ObservabilityStackService>().also { mockObservabilityStackService = it }
            }

            single<LocalTailscaleClient> {
                LocalTailscaleClient {
                    localTailscaleQueries++
                    localTailscaleState
                }
            }
            single<LocalSsmTooling> {
                LocalSsmTooling {
                    localSsmToolingQueries++
                    ssmToolFaults
                }
            }
            single<TcpReachabilityProbe> {
                TcpReachabilityProbe { host, port ->
                    probedTargets.add("$host:$port")
                    tailnetReachable && probedTargets.size > tailnetProbesBeforeReachable
                }
            }

            factory<RemoteOperationsService> { fakeRemoteOperations(get()) }
        }

    /**
     * An SSH layer that runs nothing and answers through [fakeRemoteResponse]. A command run with
     * its output shown writes one line to [nodeOutput], tagged with its host, as the real adapter does.
     */
    private fun fakeRemoteOperations(nodeOutput: NodeOutput): RemoteOperationsService =
        object : RemoteOperationsService {
            override fun executeRemotely(
                host: Host,
                command: String,
                output: Boolean,
                secret: Boolean,
            ): Response {
                if (output) {
                    echoedCommands.add(command)
                    nodeOutput.line(host.alias, NodeStream.Stdout, "ran $command", host.instanceId)
                }
                return fakeRemoteResponse(host, command)
            }

            override fun executeRemotelyWithInput(
                host: Host,
                command: String,
                input: String,
                output: Boolean,
            ): Response = executeRemotely(host, command, output, secret = false)

            override fun upload(
                host: Host,
                local: Path,
                remote: String,
                notice: String,
            ) {
                // The setup script is uploaded from a relative path that tests do not create.
                uploads += remote to
                    local
                        .toFile()
                        .takeIf { it.isFile }
                        ?.readText()
                        .orEmpty()
            }

            override fun uploadDirectory(
                host: Host,
                localDir: File,
                remoteDir: String,
            ) = Unit

            override fun replaceDirectory(
                host: Host,
                localDir: File,
                remoteDir: String,
                owner: String,
            ) = Unit

            override fun download(
                host: Host,
                remote: String,
                local: Path,
            ) = Unit

            override fun downloadDirectory(
                host: Host,
                remoteDir: String,
                localDir: File,
                includeFilters: List<String>,
                excludeFilters: List<String>,
            ) = Unit

            override fun getRemoteVersion(
                host: Host,
                inputVersion: String,
            ): Version = Version.fromString("5.0")
        }

    /**
     * What the fake SSH answers: it records readiness probes (`echo 1`) and Cilium node-fix checks
     * by alias, throws [sshFailureException] for [sshFailureAlias], and reports [missingCiliumFixes].
     */
    private fun fakeRemoteResponse(
        host: Host,
        command: String,
    ): Response {
        remoteCommands.add("${host.alias} $command")
        remoteFault(host, command)?.let { throw it }
        if (command == "echo 1") sshCheckedAliases.add(host.alias)
        val failure = sshFailureException?.takeIf { host.alias == sshFailureAlias }
        if (failure != null && sshFailuresRemaining > 0) {
            sshFailuresRemaining--
            throw failure
        }
        if (command.contains(Constants.Cilium.NODE_FIX_FILES.first())) {
            ciliumFixCheckedAliases.add(host.alias)
            return Response(missingCiliumFixes[host.alias].orEmpty().joinToString(separator = "") { "$it\n" })
        }
        // An app node's setup reads its region from instance metadata.
        if (command == ImdsRegion.COMMAND) return Response("us-west-2")
        return Response("")
    }

    /** Clears what the fakes recorded and restores their default answers. */
    private fun resetFakes() {
        nestedCommandExitCodes.clear()
        invokedCommandNames.clear()
        localTailscaleState = LocalTailscaleState.Connected
        localTailscaleQueries = 0
        ssmToolFaults = emptyList()
        localSsmToolingQueries = 0
        tailnetReachable = true
        probedTargets.clear()
        sshFailureAlias = null
        sshFailureException = null
        sshFailuresRemaining = Int.MAX_VALUE
        sshCheckedAliases.clear()
        echoedCommands.clear()
        remoteFault = { _, _ -> null }
        remoteCommands.clear()
        uploads.clear()
        missingCiliumFixes.clear()
        ciliumFixCheckedAliases.clear()
        publicIps.clear()
        happyHosts().values.flatten().forEach { publicIps[it.instanceId] = it.publicIp }
    }

    @BeforeEach
    fun setupMocks() {
        clusterStateManager = getKoin().get()
        mockS3BucketService = getKoin().get()
        mockVpcService = getKoin().get()
        mockEc2InstanceService = getKoin().get()
        mockAmiResolver = getKoin().get()
        mockClusterProvisioningService = getKoin().get()
        mockClusterConfigurationService = getKoin().get()
        mockK3sClusterService = getKoin().get()
        mockCiliumService = getKoin().get()
        mockDocumentService = getKoin().get()
        mockGrafanaClient = getKoin().get()
        mockK8sService = getKoin().get()
        mockCommandExecutor = getKoin().get()
        mockObservabilityStackService = getKoin().get()
        mockRegistryService = getKoin().get()
        accountCapacity = getKoin().get<AccountCapacity>() as FakeAccountCapacity
        outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler
        resetFakes()

        // `init` wrote the workspace state before `up` runs.
        clusterStateManager.replace(happyState())

        whenever(mockS3BucketService.ensureAccountBucket()).thenReturn("easy-db-lab-test-bucket")

        whenever(mockVpcService.createVpc(any(), any(), any())).thenReturn("vpc-123")

        // The real ClusterVpc builds the network on the mocked VpcService: one subnet per zone
        // ("<cluster>-subnet-<i>" becomes "subnet-<i+1>"), one gateway and one security group.
        whenever(mockVpcService.findOrCreateSubnet(any(), any(), any(), any(), anyOrNull())).thenAnswer { invocation ->
            "subnet-${invocation.getArgument<String>(1).substringAfterLast('-').toInt() + 1}"
        }
        whenever(mockVpcService.findOrCreateInternetGateway(any(), any(), any())).thenReturn("igw-1")
        whenever(mockVpcService.findOrCreateSecurityGroup(any(), any(), any(), any())).thenReturn("sg-1")
        whenever(mockVpcService.authorizeSecurityGroupIngress(any(), any(), any(), any(), any()))
            .thenReturn(IngressAuthorization.ADDED)

        whenever(mockEc2InstanceService.findInstancesByClusterId(any())).thenReturn(emptyMap())
        whenever(mockEc2InstanceService.describeInstanceType(any()))
            .thenReturn(InstanceTypeCapabilities(hasInstanceStore = true, supportedArchitectures = listOf("x86_64")))

        whenever(mockAmiResolver.resolveAmiId(any(), any())).thenReturn(Result.success("ami-123"))

        launching(happyHosts())

        whenever(mockClusterConfigurationService.writeAllConfigurationFiles(any(), any()))
            .thenReturn(Result.success(Unit))

        whenever(mockK3sClusterService.startServer(any(), any(), anyOrNull(), any())).thenReturn(K3sServer(K3S_URL, "token"))
        // A started agent registers with the control plane, as a real one does.
        whenever(mockK3sClusterService.joinAgent(any(), any(), any(), any())).thenAnswer { invocation ->
            plane.joined(invocation.getArgument<ClusterHost>(0).alias)
        }
        stubCiliumSuccess()

        whenever(mockK8sService.labelNode(any(), any())).thenReturn(Result.success(Unit))
        whenever(mockK8sService.applyResource(any<HasMetadata>())).thenReturn(Result.success(Unit))
        whenever(mockK8sService.ensureLocalStorageClass()).thenReturn(Result.success(Unit))
        whenever(mockK8sService.ensureLocalStorageWfcClass()).thenReturn(Result.success(Unit))

        whenever(mockObservabilityStackService.deploy(any())).thenReturn(Result.success(Unit))

        whenever(mockCommandExecutor.execute<PicoCommand>(any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val factory = invocation.arguments[0] as () -> PicoCommand
            // As DefaultCommandExecutor.checkRequirements does before every command, nested ones included.
            getKoin().get<ProxyPreflight>().clear()
            val command = factory()
            invokedCommandNames.add(command::class.simpleName ?: "unknown")
            nestedCommandExitCodes[command::class.simpleName] ?: 0
        }
    }

    /** Both Cilium steps succeed by default; a Cilium test overrides one to drive its failure. */
    private fun stubCiliumSuccess() {
        whenever(mockCiliumService.install(any(), any())).thenReturn(Result.success(Unit))
        whenever(mockCiliumService.installTailscaleMasquerade(any())).thenReturn(Result.success(Unit))
    }

    /**
     * The launch returns [hosts], reporting each server type's hosts as the real launch does when
     * RunInstances returns them, then the end of the launch.
     */
    protected fun launching(hosts: Map<ServerType, List<ClusterHost>>) {
        whenever(mockClusterProvisioningService.provisionAll(any(), any(), any(), any())).thenAnswer { invocation ->
            val callbacks = invocation.getArgument<ProvisioningCallbacks>(3)
            hosts.forEach { (serverType, launched) -> callbacks.onHostsCreated(serverType, launched) }
            callbacks.onInstancesLaunched()
            ProvisioningResult(hosts = hosts, errors = emptyMap())
        }
    }

    protected fun happyHosts(): Map<ServerType, List<ClusterHost>> =
        mapOf(
            ServerType.Control to listOf(testControlHost),
            ServerType.Database to listOf(testDbHost),
            ServerType.Stress to listOf(testAppHost),
        )

    /**
     * A ClusterState with everything `up` needs already present, and Tailscale marked active
     * so [Up.startProxyIfNeeded] and [Up.startTailscaleIfConfigured]'s inner body are both
     * skipped (the test profile has no Tailscale block) — keeping the happy-path fixture
     * from needing to model the SOCKS tunnel at all.
     */
    protected fun happyState(
        controlInstances: Int = 1,
        dbInstances: Int = 1,
        stressInstances: Int = 1,
        cni: CniMode = CniMode.Flannel,
        cidr: String? = "10.0.0.0/16",
    ): ClusterState =
        ClusterState(
            name = "test-cluster",
            networkMode = NetworkMode.Tailscale,
            target = TestProfiles.awsTarget(),
            initConfig =
                InitConfig(
                    target = AwsInitConfig(),
                    dbInstances = dbInstances,
                    stressInstances = stressInstances,
                    controlInstances = controlInstances,
                    cidr = cidr,
                    name = "test-cluster",
                    cni = cni,
                ),
        )

    protected fun tailscaleProfile(): Profile =
        TestProfiles.profile(tailscale = Tailscale("tailscale-client-id", "tailscale-client-secret"))

    /**
     * Constructs an [Up] with a zero tailnet retry interval and the bring-up's short test timing
     * ([BringUpHarness.FAST]), so tests do not sit through the production pauses. Both only affect
     * wall-clock timing and attempt counts the tests name, not which decisions are made.
     */
    protected fun newUp(): Up = Up(tailnetRetryInterval = Duration.ZERO, timing = BringUpHarness.FAST)

    private var onSave: (ClusterState) -> Unit = {}

    /** Hands every state `up` saves, as saved, to [onSave], on the saving thread. */
    protected fun recordSaves(onSave: (ClusterState) -> Unit) {
        this.onSave = onSave
    }

    /** Saves [profile] as the active profile and the happy-path cluster state; `up` reads both at use. */
    protected fun useProfile(profile: Profile) {
        clusterStateManager.replace(happyState())
        getKoin().get<ProfileStore>().replace(profile)
    }
}
