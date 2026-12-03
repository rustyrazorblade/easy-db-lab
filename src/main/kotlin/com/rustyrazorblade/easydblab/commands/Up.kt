package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.Constants
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.annotations.TriggerBackup
import com.rustyrazorblade.easydblab.commands.cassandra.WriteConfig
import com.rustyrazorblade.easydblab.commands.mixins.HostsMixin
import com.rustyrazorblade.easydblab.commands.tailscale.TailscaleStart
import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.CniMode
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.User
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.network.CidrBlock
import com.rustyrazorblade.easydblab.network.TcpReachabilityProbe
import com.rustyrazorblade.easydblab.providers.aws.DiscoveredInstance
import com.rustyrazorblade.easydblab.providers.aws.RetryUtil
import com.rustyrazorblade.easydblab.providers.aws.VpcNetworkingConfig
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import com.rustyrazorblade.easydblab.proxy.SocksProxyState
import com.rustyrazorblade.easydblab.services.CiliumInstallAnnotator
import com.rustyrazorblade.easydblab.services.CiliumNodeImageCheck
import com.rustyrazorblade.easydblab.services.CiliumService
import com.rustyrazorblade.easydblab.services.ClusterConfigurationService
import com.rustyrazorblade.easydblab.services.ClusterProvisioningService
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.ExternalIpService
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.InstanceProvisioningConfig
import com.rustyrazorblade.easydblab.services.K3sClusterConfig
import com.rustyrazorblade.easydblab.services.K3sClusterService
import com.rustyrazorblade.easydblab.services.K8sService
import com.rustyrazorblade.easydblab.services.ObservabilityStackService
import com.rustyrazorblade.easydblab.services.OptionalServicesConfig
import com.rustyrazorblade.easydblab.services.ProvisioningCallbacks
import com.rustyrazorblade.easydblab.services.ProvisioningPreflight
import com.rustyrazorblade.easydblab.services.ProvisioningResult
import com.rustyrazorblade.easydblab.services.RegistryService
import com.rustyrazorblade.easydblab.services.SshReadinessWait
import com.rustyrazorblade.easydblab.services.aws.AMIResolver
import com.rustyrazorblade.easydblab.services.aws.AccountBucketSetup
import com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureService
import com.rustyrazorblade.easydblab.services.aws.EC2InstanceService
import com.rustyrazorblade.easydblab.services.aws.InstanceSpecFactory
import com.rustyrazorblade.easydblab.services.aws.OpenSearchService
import com.rustyrazorblade.easydblab.services.documents.TestDocumentService
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import org.koin.core.component.inject
import picocli.CommandLine
import java.io.File
import java.time.Duration
import kotlin.random.Random

/**
 * Provisions and configures the complete cluster infrastructure.
 *
 * This command orchestrates parallel creation of:
 * - EC2 instances (Cassandra, Stress, Control nodes)
 * - EMR Spark cluster (if enabled)
 * - OpenSearch domain (if enabled)
 *
 * After provisioning, it configures K3s on all nodes and applies Kubernetes manifests.
 * State is persisted incrementally as each resource type completes.
 *
 * @see Init for cluster initialization (must be run first)
 * @see Down for tearing down infrastructure
 *
 * @param sshStartupDelay How long to pause before the first SSH readiness probe, giving freshly
 *   booted instances a moment before we start dialing them. Defaults to [SSH_STARTUP_DELAY] so
 *   production timing is unchanged; tests inject [java.time.Duration.ZERO] to run instantly.
 * @param tailnetRetryInterval How long to wait between probes of the control node over the
 *   tailnet while the subnet route comes up. Defaults to [TAILNET_RETRY_INTERVAL]; tests inject
 *   [java.time.Duration.ZERO] to run every attempt instantly.
 * @param sshRetryInterval How long to wait between SSH readiness attempts. Defaults to
 *   [Constants.Retry.SSH_CONNECTION_RETRY_DELAY_MS]; tests inject a short interval.
 */
@RequireProfileSetup
@RequiresProxy
@TriggerBackup
@CommandLine.Command(
    name = "up",
    description = ["Starts instances"],
)
class Up(
    private val sshStartupDelay: Duration = SSH_STARTUP_DELAY,
    private val tailnetRetryInterval: Duration = TAILNET_RETRY_INTERVAL,
    private val random: Random = Random.Default,
    private val sshRetryInterval: Duration = Duration.ofMillis(Constants.Retry.SSH_CONNECTION_RETRY_DELAY_MS),
) : PicoBaseCommand() {
    private val userConfig: User by inject()
    private val accountBucketSetup: AccountBucketSetup by inject()
    private val openSearchService: OpenSearchService by inject()
    private val vpcService: VpcService by inject()
    private val awsInfrastructureService: AwsInfrastructureService by inject()
    private val ec2InstanceService: EC2InstanceService by inject()
    private val hostOperationsService: HostOperationsService by inject()
    private val amiResolver: AMIResolver by inject()
    private val instanceSpecFactory: InstanceSpecFactory by inject()
    private val clusterProvisioningService: ClusterProvisioningService by inject()
    private val clusterConfigurationService: ClusterConfigurationService by inject()
    private val k3sClusterService: K3sClusterService by inject()
    private val ciliumService: CiliumService by inject()
    private val ciliumInstallAnnotator: CiliumInstallAnnotator by inject()
    private val ciliumNodeImageCheck: CiliumNodeImageCheck by inject()
    private val k8sService: K8sService by inject()
    private val observabilityStackService: ObservabilityStackService by inject()
    private val registryService: RegistryService by inject()
    private val socksProxyService: SocksProxyService by inject()
    private val proxyPreflight: ProxyPreflight by inject()
    private val commandExecutor: CommandExecutor by inject()
    private val externalIpService: ExternalIpService by inject()
    private val provisioningPreflight: ProvisioningPreflight by inject()
    private val testDocumentService: TestDocumentService by inject()
    private val tcpReachabilityProbe: TcpReachabilityProbe by inject()

    // Working copy loaded during execute() - modified and saved
    private lateinit var workingState: ClusterState

    companion object {
        private val log = KotlinLogging.logger {}
        private val SSH_STARTUP_DELAY = Duration.ofSeconds(5)
        private val TAILNET_RETRY_INTERVAL = Duration.ofMillis(Constants.Tailscale.REACHABILITY_RETRY_INTERVAL_MS)
    }

    // Lock for synchronizing access to workingState from parallel threads
    private val stateLock = Any()

    @CommandLine.Option(
        names = ["--no-setup", "-n"],
        description = ["Provision the instances only: skip instance setup, K3s, and AxonOps configuration"],
    )
    var noSetup = false

    @CommandLine.Mixin
    var hosts = HostsMixin()

    @CommandLine.Option(
        names = ["--az"],
        description = [
            "Availability zone for the hosts this run adds, as a letter (b) or a full name (us-west-2b). " +
                "Default: each new host goes in the zone of its alias number, as at first launch.",
        ],
    )
    var az: String = ""

    /** The tunnel the `@RequiresProxy` preflight obtained for this `up`, if it ran; see [startProxyIfNeeded]. */
    private var preflightTunnel: SocksProxyState? = null

    override fun execute() {
        // Read before any nested command runs: the executor clears the record before each command.
        preflightTunnel = proxyPreflight.tunnelForCommand()
        workingState = clusterStateManager.load()
        val initConfig =
            workingState.initConfig
                ?: error("No init config found. Please run 'easy-db-lab init' first.")

        provisioningPreflight.verify(workingState, initConfig)

        accountBucketSetup.prepare(workingState)
        testDocumentService.rebuildIndex(workingState)
        provisionInfrastructure(initConfig)
        writeConfigurationFiles()
        runNestedCommand { WriteConfig() }
        waitForSshReady()
        downloadCassandraVersions()
        setupInstancesIfNeeded()
    }

    /**
     * Runs a nested command through [commandExecutor] and aborts `up` if it fails.
     *
     * [CommandExecutor.execute] never lets a nested command's exception escape to its caller —
     * [com.rustyrazorblade.easydblab.services.DefaultCommandExecutor.executeWithLifecycle]
     * catches it, logs the cause chain, and converts it to a non-zero exit code. Callers must
     * therefore inspect the returned exit code themselves; this helper does that once so every
     * nested-command call site aborts provisioning identically instead of discarding the result.
     */
    private fun <T : PicoCommand> runNestedCommand(commandFactory: () -> T) {
        val command = commandFactory()
        val commandName = command::class.simpleName ?: "nested command"
        val exitCode = commandExecutor.execute { command }
        if (exitCode != 0) {
            error("$commandName failed during provisioning (exit code $exitCode).")
        }
    }

    /**
     * Resolves the cluster's VPC and its CIDR.
     *
     * A CIDR given with `--cidr` is used as-is. Without one, a new VPC is created on a random
     * unused block (see [createVpcOnRandomCidr]). A VPC already recorded with no CIDR is an `up`
     * interrupted between creating the VPC and persisting its CIDR; the VPC's own CIDR is read
     * from AWS and persisted, so subnets and the CNI use the block the VPC actually has.
     *
     * @return the VPC ID and the CIDR it uses
     */
    private fun resolveVpc(initConfig: InitConfig): Pair<String, String> {
        val explicitCidr = initConfig.cidr
        val existingVpcId = workingState.vpcId
        return when {
            explicitCidr != null -> createOrValidateVpc(initConfig, explicitCidr) to explicitCidr
            existingVpcId == null -> createVpcOnRandomCidr(initConfig)
            else -> {
                val cidr = vpcService.getVpcCidr(existingVpcId) ?: vpcNotFound(existingVpcId)
                persistCidr(initConfig, cidr)
                createOrValidateVpc(initConfig, cidr) to cidr
            }
        }
    }

    private fun vpcNotFound(vpcId: String): Nothing =
        error(
            "VPC $vpcId not found in AWS. It may have been deleted. " +
                "Please run 'easy-db-lab clean' and 'easy-db-lab init' to recreate.",
        )

    /**
     * Creates the VPC on a random unused `10.X.0.0/16`. If creation fails, a new random block is
     * chosen — excluding every block already tried — up to
     * [Constants.Vpc.CIDR_AUTO_SELECT_MAX_ATTEMPTS] attempts. The CIDR is persisted only once a
     * VPC exists on it, so a failed attempt never becomes the cluster's CIDR.
     */
    private fun createVpcOnRandomCidr(initConfig: InitConfig): Pair<String, String> {
        val attempted = mutableListOf<String>()
        val retry = Retry.of("create-vpc-auto-cidr", RetryUtil.createVpcAutoCidrRetryConfig())
        val created =
            Retry
                .decorateSupplier(retry) {
                    val cidr = autoSelectCidr(excluded = attempted)
                    attempted += cidr
                    createOrValidateVpc(initConfig, cidr) to cidr
                }.get()
        persistCidr(initConfig, created.second)
        return created
    }

    private fun autoSelectCidr(excluded: List<String>): String {
        val selected = CidrBlock.selectAvailable(vpcService.listAllVpcCidrs() + excluded, random)
        eventBus.emit(Event.Setup.AutoSelectedCidr(selected.value))
        return selected.value
    }

    private fun persistCidr(
        initConfig: InitConfig,
        cidr: String,
    ) {
        workingState.initConfig = initConfig.copy(cidr = cidr)
        clusterStateManager.save(workingState)
    }

    /**
     * Creates a new VPC or validates an existing one.
     *
     * If no VPC ID is stored in state, creates a new VPC with appropriate tags.
     * If a VPC ID exists, validates it still exists in AWS.
     *
     * @param initConfig Configuration containing cluster name and tags
     * @return The VPC ID to use for infrastructure
     */
    private fun createOrValidateVpc(
        initConfig: InitConfig,
        resolvedCidr: String,
    ): String {
        val existingVpcId = workingState.vpcId

        if (existingVpcId != null) {
            // Validate existing VPC still exists
            val vpcName = vpcService.getVpcName(existingVpcId) ?: vpcNotFound(existingVpcId)
            // Backfill bucket tag on VPCs created before this tag was added
            val bucket = workingState.s3Bucket
            if (bucket != null) {
                val vpcTags = vpcService.getVpcTags(existingVpcId)
                if (vpcTags[Constants.Vpc.BUCKET_TAG_KEY] == null) {
                    log.info { "Backfilling '${Constants.Vpc.BUCKET_TAG_KEY}' tag on VPC $existingVpcId" }
                    vpcService.addTagsToVpc(existingVpcId, mapOf(Constants.Vpc.BUCKET_TAG_KEY to bucket))
                }
            }

            log.info { "Using existing VPC: $existingVpcId ($vpcName)" }
            return existingVpcId
        }

        // Create new VPC
        eventBus.emit(Event.Provision.VpcCreating(initConfig.name))
        val vpcTags =
            buildMap {
                put(Constants.Vpc.TAG_KEY, Constants.Vpc.TAG_VALUE)
                put("ClusterId", workingState.clusterId)
                put(
                    Constants.Vpc.BUCKET_TAG_KEY,
                    requireNotNull(workingState.s3Bucket) { "S3 bucket must be configured before VPC creation" },
                )
                putAll(initConfig.tags)
            }

        val vpcId = vpcService.createVpc(initConfig.name, resolvedCidr, vpcTags)
        eventBus.emit(Event.Provision.VpcCreated(vpcId))

        // Save VPC ID to state
        workingState.vpcId = vpcId
        clusterStateManager.save(workingState)

        return vpcId
    }

    /**
     * Provisions all infrastructure resources in parallel.
     *
     * Creates EC2 instances, EMR clusters, and OpenSearch domains concurrently.
     * Each resource type updates cluster state atomically when complete.
     */
    private fun provisionInfrastructure(initConfig: InitConfig) {
        eventBus.emit(Event.Provision.InfrastructureStarting)

        val (vpcId, resolvedCidr) = resolveVpc(initConfig)
        val vpcInfra = setupVpcNetworking(initConfig, vpcId, resolvedCidr)
        val subnetIds = vpcInfra.subnetIds
        val securityGroupId = vpcInfra.securityGroupId
        val igwId = vpcInfra.internetGatewayId

        val baseTags =
            mapOf(
                "easy_cass_lab" to "1",
                "ClusterId" to workingState.clusterId,
            ) + initConfig.tags

        val placementSubnetId = placementSubnet(initConfig, subnetIds)
        val existingHosts = discoverExistingHosts()
        val instanceConfig =
            buildInstanceConfig(initConfig, securityGroupId, subnetIds, baseTags)
                .copy(placementSubnetId = placementSubnetId)
        val servicesConfig = buildServicesConfig(initConfig, subnetIds, securityGroupId, baseTags)

        if (initConfig.opensearchEnabled) {
            openSearchService.ensureServiceLinkedRole()
        }

        val result = executeProvisioning(instanceConfig, servicesConfig, existingHosts)
        reportProvisioningFailures(result)

        // Persist all discovered+provisioned hosts (existing hosts are in result.hosts but
        // onHostsCreated is only fired for newly created ones, so we sync the full set here).
        synchronized(stateLock) {
            workingState.updateHosts(result.hosts)
            clusterStateManager.save(workingState)
        }

        finalizeInfrastructureState(vpcId, subnetIds, securityGroupId, igwId)

        printProvisioningSuccessMessage()
        eventBus.emit(
            Event.Provision.ClusterStateUpdated(
                result.hosts.values
                    .flatten()
                    .size,
            ),
        )
    }

    /**
     * The subnet of the zone named by [az], or null when it is blank. The cluster has one subnet per
     * zone, in the order of [clusterZones], so the zone's position is its subnet's.
     *
     * @throws IllegalArgumentException if the cluster has no subnet in that zone
     */
    private fun placementSubnet(
        initConfig: InitConfig,
        subnetIds: List<String>,
    ): String? {
        if (az.isBlank()) return null
        val zone = if (az.length == 1) initConfig.region + az else az
        val zones = clusterZones(initConfig).map { initConfig.region + it }
        val index = zones.indexOf(zone)
        require(index in subnetIds.indices) {
            "--az $zone: the cluster has no subnet in that zone; its zones are ${zones.joinToString(", ")}"
        }
        return subnetIds[index]
    }

    /** The zone letters the cluster has a subnet in, in subnet order. */
    private fun clusterZones(initConfig: InitConfig): List<String> = initConfig.azs.ifEmpty { listOf("a", "b", "c") }

    private fun setupVpcNetworking(
        initConfig: InitConfig,
        vpcId: String,
        resolvedCidr: String,
    ) = awsInfrastructureService.setupVpcNetworking(
        VpcNetworkingConfig(
            vpcId = vpcId,
            clusterName = initConfig.name,
            clusterId = workingState.clusterId,
            region = initConfig.region,
            availabilityZones = clusterZones(initConfig),
            isOpen = initConfig.open,
            tags = initConfig.tags,
            vpcCidr = resolvedCidr,
        ),
    ) { externalIpService.getExternalIpAddress() }

    private fun discoverExistingHosts(): Map<ServerType, List<ClusterHost>> {
        val existingInstances = ec2InstanceService.findInstancesByClusterId(workingState.clusterId)
        logExistingInstances(existingInstances)
        return existingInstances.mapValues { (_, instances) ->
            instances.map { it.toClusterHost() }
        }
    }

    private fun buildInstanceConfig(
        initConfig: InitConfig,
        securityGroupId: String,
        subnetIds: List<String>,
        baseTags: Map<String, String>,
    ): InstanceProvisioningConfig {
        val existingInstances = ec2InstanceService.findInstancesByClusterId(workingState.clusterId)
        // One DescribeInstanceTypes query reports both instance-store presence and supported
        // architectures; take instance-store from it rather than a second per-type API call.
        val dbCapabilities = ec2InstanceService.describeInstanceType(initConfig.instanceType)
        val launchingGroups = launchingNodeGroups(initConfig)
        val amiByArch = resolveAmisByArch(initConfig, launchingGroups)
        logResolvedGroupAmis(launchingGroups, amiByArch)
        val instanceSpecs =
            instanceSpecFactory.createInstanceSpecs(
                initConfig,
                existingInstances,
                dbCapabilities.hasInstanceStore,
                amiByArch,
            )
        return InstanceProvisioningConfig(
            specs = instanceSpecs,
            securityGroupId = securityGroupId,
            subnetIds = subnetIds,
            tags = baseTags,
            clusterName = initConfig.name,
            userConfig = userConfig,
        )
    }

    /**
     * A node group that will launch at least one instance, paired with the instance type and CPU
     * architecture that drive its AMI selection.
     */
    private data class NodeGroupArch(
        val serverType: ServerType,
        val instanceType: String,
        val arch: Arch,
    )

    /**
     * The node groups that will actually launch instances, i.e. those with a configured count above
     * zero. A group with zero nodes (commonly the application group) contributes no architecture, so
     * `up` never resolves or requires an AMI for an image it will not use.
     */
    private fun launchingNodeGroups(initConfig: InitConfig): List<NodeGroupArch> =
        buildList {
            if (initConfig.cassandraInstances > 0) {
                add(NodeGroupArch(ServerType.Cassandra, initConfig.instanceType, Arch.valueOf(initConfig.dbArch)))
            }
            if (initConfig.stressInstances > 0) {
                add(NodeGroupArch(ServerType.Stress, initConfig.stressInstanceType, Arch.valueOf(initConfig.appArch)))
            }
            if (initConfig.controlInstances > 0) {
                add(NodeGroupArch(ServerType.Control, initConfig.controlInstanceType, Arch.valueOf(initConfig.controlArch)))
            }
        }

    /**
     * Resolves one AMI per distinct CPU architecture across the cluster's launching node groups.
     *
     * A mixed-architecture cluster (e.g. an arm64 database group and an x86_64 application group)
     * resolves each distinct architecture exactly once; the resulting map is attached per group so
     * every node boots from the image matching its own architecture. Architectures that belong only
     * to node groups with zero nodes are not resolved, so `up` does not demand an unused image.
     */
    private fun resolveAmisByArch(
        initConfig: InitConfig,
        launchingGroups: List<NodeGroupArch>,
    ): Map<Arch, String> =
        launchingGroups
            .map { it.arch }
            .distinct()
            .associateWith { arch ->
                amiResolver.resolveAmiId(initConfig.ami, arch.type).getOrElse { error ->
                    error(error.message ?: "Failed to resolve AMI for architecture $arch")
                }
            }

    /**
     * Logs the per-group architecture/AMI decision on the success path so a mixed-architecture
     * launch is diagnosable: each launching group's instance type, derived CPU architecture, and the
     * AMI selected for it.
     */
    private fun logResolvedGroupAmis(
        launchingGroups: List<NodeGroupArch>,
        amiByArch: Map<Arch, String>,
    ) {
        log.info {
            "Resolved per-group AMIs: " +
                launchingGroups.joinToString { group ->
                    "${group.serverType}[${group.instanceType}/${group.arch}]=${amiByArch[group.arch]}"
                }
        }
    }

    private fun buildServicesConfig(
        initConfig: InitConfig,
        subnetIds: List<String>,
        securityGroupId: String,
        baseTags: Map<String, String>,
    ) = OptionalServicesConfig(
        initConfig = initConfig,
        subnetId = subnetIds.first(),
        securityGroupId = securityGroupId,
        tags = baseTags,
        clusterState = workingState,
    )

    private fun executeProvisioning(
        instanceConfig: InstanceProvisioningConfig,
        servicesConfig: OptionalServicesConfig,
        existingHosts: Map<ServerType, List<ClusterHost>>,
    ) = clusterProvisioningService.provisionAll(
        instanceConfig = instanceConfig,
        servicesConfig = servicesConfig,
        existingHosts = existingHosts,
        callbacks =
            ProvisioningCallbacks(
                onHostsCreated = { serverType, hosts ->
                    synchronized(stateLock) {
                        val allHosts = workingState.hosts.toMutableMap()
                        allHosts[serverType] = (allHosts[serverType] ?: emptyList()) + hosts
                        workingState.updateHosts(allHosts)
                        clusterStateManager.save(workingState)
                    }
                },
                onEmrCreated = { emrState ->
                    synchronized(stateLock) {
                        workingState.updateEmrCluster(emrState)
                        clusterStateManager.save(workingState)
                    }
                    eventBus.emit(Event.Provision.EmrReady(emrState.masterPublicDns ?: "unknown"))
                },
                onOpenSearchCreated = { osState ->
                    synchronized(stateLock) {
                        workingState.updateOpenSearchDomain(osState)
                        clusterStateManager.save(workingState)
                    }
                    eventBus.emit(Event.Provision.OpenSearchReady(osState.endpoint ?: "unknown"))
                    osState.dashboardsEndpoint?.let {
                        eventBus.emit(Event.Provision.OpenSearchDashboards("Dashboards: $it"))
                    }
                },
            ),
    )

    private fun reportProvisioningFailures(result: ProvisioningResult) {
        if (result.errors.isNotEmpty()) {
            eventBus.emit(Event.Provision.InfrastructureFailureHeader)
            result.errors.forEach { (resource, error) ->
                eventBus.emit(Event.Provision.InfrastructureFailure(resource, error.message ?: "Unknown error"))
            }
            error(
                "Failed to create ${result.errors.size} infrastructure resource(s): " +
                    result.errors.keys.joinToString(", "),
            )
        }
    }

    private fun finalizeInfrastructureState(
        vpcId: String,
        subnetIds: List<String>,
        securityGroupId: String,
        igwId: String?,
    ) {
        synchronized(stateLock) {
            workingState.updateInfrastructure(
                InfrastructureState(
                    vpcId = vpcId,
                    region = userConfig.region,
                    subnetIds = subnetIds,
                    securityGroupId = securityGroupId,
                    internetGatewayId = igwId,
                ),
            )
            workingState.markInfrastructureUp()
            clusterStateManager.save(workingState)
        }
    }

    private fun logExistingInstances(existingInstances: Map<ServerType, List<DiscoveredInstance>>) {
        if (existingInstances.values.flatten().isNotEmpty()) {
            val cassandra = existingInstances[ServerType.Cassandra]?.size ?: 0
            val stress = existingInstances[ServerType.Stress]?.size ?: 0
            val control = existingInstances[ServerType.Control]?.size ?: 0
            eventBus.emit(Event.Provision.InstancesDiscovered(cassandra, stress, control))
        }
    }

    private fun printProvisioningSuccessMessage() {
        eventBus.emit(Event.Provision.ProvisioningComplete)
        eventBus.emit(Event.Provision.WritingSshConfig)
        eventBus.emit(Event.Provision.SourceEnvInstruction)
        eventBus.emit(Event.Provision.CassandraPatchInstruction)
    }

    /** Writes SSH config, environment files, and AxonOps configuration to the working directory. */
    private fun writeConfigurationFiles() {
        clusterConfigurationService
            .writeAllConfigurationFiles(
                context.workingDirectory.toPath(),
                workingState,
                userConfig,
            ).getOrThrow()
    }

    /** Waits for SSH on the control node and the database hosts; see [SshReadinessWait]. */
    private fun waitForSshReady() {
        SshReadinessWait(hostOperationsService, remoteOps, eventBus, sshStartupDelay, sshRetryInterval)
            .await(workingState.hosts, databaseHostFilter = hosts.hostList)
    }

    /** Downloads Cassandra version metadata from db hosts. Meaningless for the control node. */
    private fun downloadCassandraVersions() {
        hostOperationsService.withHosts(
            workingState.hosts,
            ServerType.Cassandra,
            hosts.hostList,
        ) { clusterHost ->
            val host = clusterHost.toHost()
            val versionsFile = File(context.workingDirectory, "cassandra_versions.yaml")
            if (!versionsFile.exists()) {
                remoteOps.download(
                    host,
                    "/etc/cassandra_versions.yaml",
                    versionsFile.toPath(),
                )
            }
        }
    }

    /**
     * Runs instance setup, K3s configuration, and optional AxonOps setup unless --no-setup. Either way
     * `up` starts or reuses the SOCKS tunnel and reports it once: under --no-setup the tunnel may come
     * from the `@RequiresProxy` preflight, which reports nothing.
     */
    private fun setupInstancesIfNeeded() {
        if (noSetup) {
            eventBus.emit(Event.Provision.SkippingNodeSetup)
            startProxyIfNeeded()
        } else {
            runNestedCommand { SetupInstance() }
            startTailscaleIfConfigured()
            verifyControlNodeReachableOverTailscale()
            startProxyIfNeeded()
            startK3sOnAllNodes()

            if (userConfig.isAxonOpsEnabled()) {
                eventBus.emit(Event.Provision.AxonOpsSetup(userConfig.axonOpsOrg))
                runNestedCommand { ConfigureAxonOps() }
            }
        }
    }

    /**
     * Starts the SOCKS5 proxy to the control node when Tailscale is not active.
     *
     * Proxy and Tailscale are mutually exclusive networking paths to the private cluster.
     * Both are started at the same point so that subsequent K3s setup, kubectl, and
     * fabric8 operations can reach the cluster API without Tailscale. The service is always asked, so
     * a tunnel that died since the preflight is restarted before K3s setup dials it. The tunnel is
     * reported once, as `socks start` reports it, with its port for a browser, and as what happened in
     * this invocation: when the service reports the tunnel the preflight already started or reused still running (the same control
     * node and port), its `reused` flag is the preflight's, because the service would now call a
     * tunnel it just started "already running".
     */
    private fun startProxyIfNeeded() {
        if (workingState.isTailscaleEnabled()) return
        val controlHost = workingState.hosts[ServerType.Control]?.firstOrNull() ?: return
        log.info { "Starting SOCKS5 proxy to ${controlHost.alias} for K8s API access" }
        val proxy = socksProxyService.ensureRunning(controlHost)
        // Only the same live tunnel keeps the preflight's flag: one the recheck had to start again is
        // new, even on the same port.
        val fromPreflight =
            preflightTunnel?.takeIf {
                proxy.reused && it.gatewayHost.privateIp == controlHost.privateIp && it.localPort == proxy.localPort
            }
        eventBus.emit(Event.Proxy.TunnelReady(port = proxy.localPort, reused = fromPreflight?.reused ?: proxy.reused))
    }

    /**
     * Starts Tailscale VPN on the control node if credentials are configured.
     *
     * This enables secure remote access to the cluster through Tailscale's VPN. A requested
     * networking path that fails to come up is a failed provision: this aborts `up` rather than
     * warning and continuing, but preserves the manual-setup instruction in the thrown message
     * so the user still knows how to recover.
     */
    private fun startTailscaleIfConfigured() {
        if (!workingState.isTailscaleEnabled()) return
        if (userConfig.tailscaleClientId.isNotBlank() && userConfig.tailscaleClientSecret.isNotBlank()) {
            eventBus.emit(Event.Provision.TailscaleStarting)
            val exitCode = commandExecutor.execute { TailscaleStart() }
            if (exitCode != 0) {
                error(
                    "Failed to start Tailscale VPN (exit code $exitCode). " +
                        "You can manually start it later with: easy-db-lab tailscale start",
                )
            }
        }
    }

    /**
     * Waits until this machine can reach the control node's private IP over the tailnet, before
     * any step depends on that route.
     *
     * [startTailscaleIfConfigured] checks only that the *control node* joined the tailnet, which
     * says nothing about whether this machine has a route to it: the subnet route the control
     * node advertises has to be approved, and it takes a while to propagate to the operator's own
     * client even once it is. Without this wait, that gap surfaces as a 30-second Fabric8 timeout
     * to a private IP once K3s is running.
     *
     * The probe dials the control node's `sshd`, not the Kubernetes API, because K3s has not
     * started yet at this point in `up`; `sshd` is definitionally listening, having just run
     * setup. Each connect uses a short timeout, and the probe repeats at [tailnetRetryInterval]
     * up to [Constants.Tailscale.REACHABILITY_MAX_ATTEMPTS] times; only after the last one fails
     * is the route treated as missing.
     */
    private fun verifyControlNodeReachableOverTailscale() {
        if (!workingState.isTailscaleEnabled()) return
        val controlHost = workingState.hosts[ServerType.Control]?.firstOrNull() ?: return
        val port = Constants.Network.SSH_PORT
        val maxAttempts = Constants.Tailscale.REACHABILITY_MAX_ATTEMPTS

        val retry =
            Retry.of(
                "tailnet-reachability",
                RetryUtil.createBooleanPollRetryConfig(Constants.Tailscale.REACHABILITY_MAX_ATTEMPTS, tailnetRetryInterval),
            )
        retry.eventPublisher.onRetry { event ->
            val attempt = event.numberOfRetryAttempts
            eventBus.emit(Event.Tailscale.RouteWaiting(controlHost.alias, controlHost.privateIp, port, attempt, maxAttempts))
        }
        if (retry.executeSupplier { tcpReachabilityProbe.isReachable(controlHost.privateIp, port) }) return

        eventBus.emit(Event.Tailscale.ControlNodeUnreachable(controlHost.alias, controlHost.privateIp, port))
        val cidr = workingState.initConfig?.cidr ?: Constants.Vpc.DEFAULT_CIDR
        val waited = tailnetRetryInterval.multipliedBy((maxAttempts - 1).toLong()).toSeconds()
        error(
            "Tailscale started on ${controlHost.alias}, but this machine cannot reach it at " +
                "${controlHost.privateIp}:$port over the tailnet " +
                "after $maxAttempts attempts over $waited seconds. " +
                "The control node joined the tailnet, so the missing piece is the route from this machine. " +
                "Confirm 'tailscale status' on this machine lists ${controlHost.alias}, and approve the subnet " +
                "route $cidr for ${controlHost.alias} at https://login.tailscale.com/admin/machines. " +
                "Then run 'easy-db-lab up' again.",
        )
    }

    /**
     * Deletes the K3s node of each worker host this run joins whose node belongs to a host that is
     * gone. A host that replaces a lost one takes the lost host's alias, and K3s refuses a node name
     * that another host registered. It runs once the server is up, before any agent joins.
     */
    private fun removeStaleWorkerNodes(controlHost: ClusterHost) {
        val hostFilter =
            hosts.hostList
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        listOf(ServerType.Cassandra, ServerType.Stress)
            .flatMap { workingState.hosts[it].orEmpty() }
            .filter { hostFilter.isEmpty() || it.alias in hostFilter }
            .forEach { host -> k8sService.removeStaleNode(controlHost, host.alias, host.privateIp).getOrThrow() }
    }

    /** Installs Cilium as the K3s CNI on the control node in ENI native-routing mode. */
    private fun installCilium() {
        val controlHosts = workingState.hosts[ServerType.Control] ?: emptyList()
        val vpcCidr =
            requireNotNull(workingState.initConfig?.cidr) {
                "VPC CIDR must be resolved before installing Cilium"
            }
        val controlHost = controlHosts.first().toHost()
        ciliumService.install(controlHost, vpcCidr).getOrThrow()
        // The control node is the tailnet subnet router. Cilium's NAT chain ACCEPTs tailnet
        // packets to the db nodes before Tailscale can masquerade them, so the db nodes are
        // unreachable over the tailnet until this chain is in place. Owned by the Cilium install
        // path because the need is Cilium's; Tailscale itself is already up by this point.
        if (workingState.isTailscaleEnabled()) {
            ciliumService.installTailscaleMasquerade(controlHost).getOrThrow()
        }
    }

    /**
     * Fails `up` before K3s starts when any node was launched from an AMI that predates the Cilium
     * node fixes. Such a node joins the cluster normally and only drops off the network once Cilium
     * attaches its second ENI, far into `up`; checking here names the node and the remedy instead.
     */
    private fun verifyNodesCarryCiliumFixes() {
        val lacking = ciliumNodeImageCheck.nodesMissingFixes(workingState.hosts.values.flatten())
        if (lacking.isEmpty()) return
        val event =
            Event.Cilium.NodeImageMissingFixes(
                nodes = lacking.map { it.node },
                missingFiles = lacking.flatMap { it.missingFiles }.distinct(),
            )
        eventBus.emit(event)
        error(event.toDisplayString())
    }

    /** Starts K3s server on control node and joins Cassandra/Stress nodes as agents. */
    private fun startK3sOnAllNodes() {
        val controlHosts = workingState.hosts[ServerType.Control] ?: emptyList()
        val ciliumEnabled = workingState.initConfig?.cni == CniMode.Cilium
        if (ciliumEnabled) verifyNodesCarryCiliumFixes()

        // Configure registry TLS before K3s starts so registries.yaml is in place
        configureRegistryTls()

        val config =
            K3sClusterConfig(
                controlHost = controlHosts.first(),
                workerHosts =
                    mapOf(
                        ServerType.Cassandra to (workingState.hosts[ServerType.Cassandra] ?: emptyList()),
                        ServerType.Stress to (workingState.hosts[ServerType.Stress] ?: emptyList()),
                    ),
                kubeconfigPath = File(context.workingDirectory, "kubeconfig").toPath(),
                hostFilter = hosts.hostList,
                clusterState = workingState,
                useCustomCni = ciliumEnabled,
                onServerReady = {
                    removeStaleWorkerNodes(controlHosts.first())
                    if (ciliumEnabled) installCilium()
                },
            )

        val result = k3sClusterService.setupCluster(config)

        if (!result.isSuccessful) {
            result.errors.forEach { (operation, error) ->
                log.error(error) { "K3s setup failed: $operation" }
            }
            error("K3s cluster setup failed: " + result.errors.keys.joinToString(", "))
        }

        // Label db and app nodes with ordinals for StatefulSet pod-to-node pinning
        labelNodesWithOrdinals(controlHosts.first())

        // Ensure StorageClasses exist for Local PVs
        k8sService.ensureLocalStorageClass(controlHosts.first()).getOrThrow()
        k8sService.ensureLocalStorageWfcClass(controlHosts.first()).getOrThrow()

        // Bring-up drives the observability stack service directly rather than the
        // `grafana update-config` command: on a redirect cluster that command refuses, but bring-up
        // must still deploy the collectors pointed at the external stack. The service is the shared
        // deploy path; the command is the operator-facing local-stack reconfigure wrapper.
        observabilityStackService
            .deploy(controlHosts.first())
            .getOrElse { exception ->
                error("Observability stack deployment failed during provisioning: ${exception.message}")
            }

        // Grafana exists only now, and only in local mode: post the Cilium install markers that
        // were recorded on the server-ready hook. A redirect cluster has no local Grafana to mark.
        if (workingState.initConfig?.telemetryRedirect == null) {
            postCiliumInstallAnnotations(controlHosts.first())
        }
    }

    /**
     * Posts the Cilium install window annotations recorded during K3s bring-up. A failure here is
     * reported, not fatal: the cluster is up and only the dashboard marker is missing.
     */
    private fun postCiliumInstallAnnotations(controlHost: ClusterHost) {
        ciliumInstallAnnotator
            .post(controlHost)
            .onSuccess { posted ->
                posted.forEach { (request, response) ->
                    eventBus.emit(
                        Event.Grafana.AnnotationCreated(
                            id = response.id,
                            text = request.text,
                            tags = request.tags,
                            time = request.time,
                        ),
                    )
                }
            }.onFailure { exception ->
                eventBus.emit(Event.Grafana.AnnotationFailed(exception.message ?: exception.toString()))
            }
    }

    /**
     * Labels db and app nodes with ordinal values for StatefulSet pod-to-node pinning,
     * and labels the control node with type=control for the OTel k8s_attributes processor.
     *
     * This enables workloads (ClickHouse, Presto, etc.) to guarantee that pod X runs on node X
     * by using Local PersistentVolumes with node affinity. The ordinal is the alias number, not
     * the list position, so a host keeps its ordinal (and its PVs) when another host is lost or
     * added. Each node also gets its zone, so a replacement can be checked against the lost node's.
     */
    private fun labelNodesWithOrdinals(controlHost: ClusterHost) {
        // Label control node with type=control (db and app nodes get this via K3s agent config)
        k8sService.labelNode(controlHost, controlHost.alias, mapOf("type" to "control")).getOrThrow()

        val dbHosts = workingState.hosts[ServerType.Cassandra] ?: emptyList()
        val appHosts = workingState.hosts[ServerType.Stress] ?: emptyList()

        // Zero db nodes is a legal configuration (e.g. Trino + OpenSearch) — this is a skip
        // because there is nothing to do, not a failure, so it must never warn.
        if (dbHosts.isEmpty()) {
            log.debug { "No db nodes found, skipping db node labeling" }
        } else {
            eventBus.emit(Event.Provision.NodeLabeling(dbHosts.size))
            dbHosts.forEachIndexed { index, host ->
                k8sService.labelNode(controlHost, host.alias, placementLabels(host, index)).getOrThrow()
            }
            eventBus.emit(Event.Provision.NodeLabelingComplete)
        }

        if (appHosts.isNotEmpty()) {
            eventBus.emit(Event.Provision.NodeLabeling(count = appHosts.size, nodeType = "app"))
            appHosts.forEachIndexed { index, host ->
                k8sService.labelNode(controlHost, host.alias, placementLabels(host, index)).getOrThrow()
            }
            eventBus.emit(Event.Provision.NodeLabelingComplete)
        }
    }

    /** The ordinal and zone labels of [host]; [index] is the ordinal only for an alias with no number. */
    private fun placementLabels(
        host: ClusterHost,
        index: Int,
    ): Map<String, String> =
        mapOf(Constants.NODE_ORDINAL_LABEL to (host.ordinal() ?: index).toString()) +
            host.availabilityZone
                .takeIf { it.isNotBlank() }
                ?.let { mapOf(Constants.ZONE_LABEL to it) }
                .orEmpty()

    /**
     * Configures TLS for the container registry.
     *
     * Generates a self-signed certificate on the control node and configures both containerd
     * and K3s registries.yaml on all nodes to trust the registry. This must happen before K3s
     * starts so that K3s picks up the HTTPS registry configuration.
     */
    private fun configureRegistryTls() {
        val controlHosts = workingState.hosts[ServerType.Control] ?: emptyList()
        val s3Bucket = checkNotNull(workingState.s3Bucket) { "S3 bucket must be configured before registry TLS setup" }

        val controlHost = controlHosts.first().toHost()
        val registryHost = controlHost.private

        // Generate cert on control node and upload to S3
        registryService.generateAndUploadCert(controlHost, s3Bucket)

        // Configure containerd on ALL nodes to trust the registry
        val allHosts =
            (workingState.hosts[ServerType.Control] ?: emptyList()) +
                (workingState.hosts[ServerType.Cassandra] ?: emptyList()) +
                (workingState.hosts[ServerType.Stress] ?: emptyList())

        allHosts.forEach { clusterHost ->
            registryService.configureTlsOnNode(clusterHost.toHost(), registryHost, s3Bucket)
        }

        eventBus.emit(Event.Registry.TlsConfigured)
    }
}
