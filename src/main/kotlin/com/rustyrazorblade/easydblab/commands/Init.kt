package com.rustyrazorblade.easydblab.commands

import com.fasterxml.jackson.annotation.JsonIgnore
import com.rustyrazorblade.easydblab.annotations.BindsWorkspace
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.commands.converters.PicoAZConverter
import com.rustyrazorblade.easydblab.commands.converters.PicoCniModeConverter
import com.rustyrazorblade.easydblab.commands.converters.PicoPositionalClusterNameConverter
import com.rustyrazorblade.easydblab.commands.managed.ManagedClusterCommands
import com.rustyrazorblade.easydblab.commands.mixins.OpenSearchInitMixin
import com.rustyrazorblade.easydblab.commands.mixins.SparkInitMixin
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.CniMode
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.NetworkMode
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.vpcId
import com.rustyrazorblade.easydblab.configuration.aws.vpcSupplied
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.activeLocation
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.network.CidrBlock
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.LiveInfrastructureLookup
import com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureService
import com.rustyrazorblade.easydblab.services.aws.DataDiskRequirement
import com.rustyrazorblade.easydblab.services.aws.EC2InstanceService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters
import java.time.LocalDate

/**
 * Initialize this directory for easy-db-lab.
 *
 * IMPORTANT: This command only sets up local configuration files and state.
 * It does NOT provision any AWS infrastructure (VPC, EC2 instances, etc.).
 *
 * Responsibilities of init:
 * - Create and configure state.json with cluster configuration
 * - Extract resource files (manifests, scripts, etc.)
 * - Validate AWS credentials and configuration
 * - Store user-provided tags for later use during provisioning
 *
 * What init does NOT do:
 * - Create VPCs (done by 'up')
 * - Create EC2 instances (done by 'up')
 * - Create S3 buckets (done by 'up')
 * - Create any other AWS resources
 *
 * To provision infrastructure after init, use:
 * - `easy-db-lab up` to create all AWS resources
 * - Or use `init --up` to combine both steps
 *
 * @see Up for infrastructure provisioning
 * @see Down for tearing down infrastructure
 */
@BindsWorkspace
@RequireProfileSetup
@Command(
    name = "init",
    description = ["Initialize this directory for easy-db-lab"],
)
class Init : PicoBaseCommand() {
    private val profile: ProfileAccess by inject()
    private val plugins: TargetPlugins by inject()
    private val previews: PreviewDestinations by inject()
    private val commandExecutor: CommandExecutor by inject()
    private val ec2InstanceService: EC2InstanceService by inject()
    private val infrastructureService: AwsInfrastructureService by inject()
    private val liveInfrastructure by lazy { LiveInfrastructureLookup(clusterStateManager, infrastructureService) }

    companion object {
        private const val DEFAULT_DB_INSTANCE_COUNT = 3

        /** The `--ebs.size` a user who does not give it gets. */
        const val DEFAULT_EBS_SIZE_GB = 256

        /** The application instance type a user who gives neither `--app.instance-type` nor `--stress-instance` gets. */
        val DEFAULT_APP_INSTANCE_TYPE: String = System.getenv("EASY_DB_LAB_STRESS_INSTANCE_TYPE") ?: Constants.InstanceTypes.APP

        /** Control node instance type. Kept in sync with [InitConfig] control defaults. */
        const val DEFAULT_CONTROL_INSTANCE_TYPE = Constants.InstanceTypes.CONTROL

        /** Classpath directory holding the OTel agent's Cassandra JMX rule files. */
        private const val CASSANDRA_RESOURCE_DIR = "/com/rustyrazorblade/easydblab/configuration/cassandra"

        @JsonIgnore val log = KotlinLogging.logger {}
    }

    @Option(
        names = ["--db", "--cassandra", "-c"],
        description = ["Legacy alias for --db.count. Number of database instances"],
    )
    var dbInstances = DEFAULT_DB_INSTANCE_COUNT

    @Option(
        names = ["--db.count"],
        description = ["Number of database instances. Takes precedence over the legacy --db/--cassandra/-c alias"],
    )
    var dbCount: Int? = null

    @Option(
        names = ["--app", "--stress", "-s"],
        description = ["Legacy alias for --app.count. Number of application instances"],
    )
    var stressInstances = 0

    @Option(
        names = ["--app.count"],
        description = ["Number of application instances. Takes precedence over the legacy --app/--stress/-s alias"],
    )
    var appCount: Int? = null

    @Option(
        names = ["--up"],
        description = ["Start instances automatically"],
    )
    var start = false

    @Option(
        names = ["--quiet", "-q"],
        description = ["With --up: hide the output of each node's scripts; Ready lines, progress and failures still print"],
    )
    var quiet = false

    @Option(
        names = ["--instance", "-i"],
        description = [
            "Legacy alias for --db.instance-type. Database instance type. " +
                "Set EASY_DB_LAB_INSTANCE_TYPE to set a default.",
        ],
    )
    var instanceType: String = System.getenv("EASY_DB_LAB_INSTANCE_TYPE") ?: Constants.InstanceTypes.DB

    @Option(
        names = ["--db.instance-type"],
        description = [
            "Database instance type. Takes precedence over the legacy --instance/-i alias.",
        ],
    )
    var dbInstanceType: String? = null

    @Option(
        names = ["--stress-instance", "-si", "--si"],
        description = [
            "Legacy alias for --app.instance-type. Application (stress) instance type. " +
                "Set EASY_DB_LAB_STRESS_INSTANCE_TYPE to set a default.",
        ],
    )
    var stressInstanceType: String = DEFAULT_APP_INSTANCE_TYPE

    @Option(
        names = ["--app.instance-type"],
        description = [
            "Application (stress) instance type. " +
                "Takes precedence over the legacy --stress-instance/-si alias.",
        ],
    )
    var appInstanceType: String? = null

    @Option(
        names = ["--azs", "--az", "-z"],
        description = ["Limit to specified availability zones (at most 8)"],
        converter = [PicoAZConverter::class],
    )
    var azs: List<String> = listOf()

    @Option(
        names = ["--until"],
        description = ["Specify when the instances can be deleted"],
    )
    var until: String = LocalDate.now().plusDays(1).toString()

    @Option(
        names = ["--ami"],
        description = ["AMI. Set EASY_DB_LAB_AMI to override the default."],
    )
    var ami: String = System.getenv("EASY_DB_LAB_AMI").orEmpty()

    @Option(
        names = ["--open"],
        negatable = true,
        description = [
            "Unrestricted access: SSH on a VM cluster. A managed cluster's API endpoint is open by default;",
            "--no-open narrows it to this machine's address.",
        ],
    )
    var open: Boolean? = null

    @Option(
        names = ["--ebs.type"],
        description = ["EBS Volume Type (NONE, gp2, gp3, io1, io2)"],
    )
    var ebsType = "NONE"

    @Option(
        names = ["--ebs.size"],
        description = ["EBS Volume Size (in GB)"],
    )
    var ebsSize = DEFAULT_EBS_SIZE_GB

    @Option(
        names = ["--ebs.iops"],
        description = ["EBS Volume IOPS (note: only applies if '--ebs.type gp3'"],
    )
    var ebsIops = 0

    @Option(
        names = ["--ebs.throughput"],
        description = ["EBS Volume Throughput (note: only applies if '--ebs.type gp3')"],
    )
    var ebsThroughput = 0

    @Option(
        names = ["--ebs.optimized"],
        description = ["Set EBS-Optimized instance (only supported for EBS-optimized instance types"],
    )
    var ebsOptimized = false

    @Parameters(
        description = ["Cluster name"],
        defaultValue = "test",
    )
    var name = "test"

    /** Never holds a value: its converter throws, so `--name` fails at parse time naming the positional form. */
    @Option(
        names = ["--name"],
        hidden = true,
        converter = [PicoPositionalClusterNameConverter::class],
        description = ["Not an option. The cluster name is positional: init <name>"],
    )
    var misplacedName: String? = null

    @Mixin
    var spark = SparkInitMixin()

    @Mixin
    var opensearch = OpenSearchInitMixin()

    @Option(
        names = ["--tag"],
        description = ["Tag instances (format: key=value, can be repeated)"],
        arity = "1..*",
        split = ",",
    )
    var tags: Map<String, String> = mutableMapOf()

    @Option(
        names = ["--clean"],
        description = ["Clean existing configuration before initializing"],
    )
    var clean = false

    @Option(
        names = ["--no-tailscale"],
        description = ["Disable Tailscale even if credentials are configured in profile"],
    )
    var noTailscale = false

    @Option(
        names = ["--vpc"],
        description = ["Use an existing VPC ID instead of creating a new one"],
    )
    var existingVpcId: String? = null

    @Option(
        names = ["--cidr"],
        description = [
            "VPC CIDR block (e.g. 10.2.0.0/16). Must be /25 or larger; it is split into eight equal subnets. " +
                "Omit to auto-select a non-conflicting block.",
        ],
    )
    var cidr: String? = null

    @Option(
        names = ["--cni"],
        description = [
            "Pod-network CNI: 'cilium' (default) uses Cilium ENI native routing (no encapsulation); " +
                "'flannel' uses K3s's built-in Flannel overlay.",
        ],
        converter = [PicoCniModeConverter::class],
    )
    var cni: CniMode = CniMode.Cilium

    @Option(
        names = ["--tenant"],
        description = [
            "Observability tenant the cluster's traces, profiles, metrics, logs and annotations " +
                "belong to (default: default). Must match ^[a-z][a-z0-9_-]{0,62}$.",
        ],
    )
    var tenant: String = Constants.Observability.DEFAULT_TENANT

    @Option(
        names = ["--redirect-telemetry"],
        description = [
            "Ship all telemetry to an external observability stack at this base host instead of " +
                "standing up local backends. The four signal endpoints are derived from the host " +
                "and the known stack ports; override any with the --redirect-*-endpoint options.",
        ],
    )
    var redirectTelemetry: String? = null

    @Option(
        names = ["--redirect-metrics-endpoint"],
        description = ["Override the derived metrics remote-write URL for --redirect-telemetry."],
    )
    var redirectMetricsEndpoint: String? = null

    @Option(
        names = ["--redirect-logs-endpoint"],
        description = ["Override the derived logs OTLP ingest URL for --redirect-telemetry."],
    )
    var redirectLogsEndpoint: String? = null

    @Option(
        names = ["--redirect-traces-endpoint"],
        description = ["Override the derived Tempo OTLP endpoint (host:port) for --redirect-telemetry."],
    )
    var redirectTracesEndpoint: String? = null

    @Option(
        names = ["--redirect-profiles-endpoint"],
        description = ["Override the derived Pyroscope ingest base URL for --redirect-telemetry."],
    )
    var redirectProfilesEndpoint: String? = null

    /**
     * The telemetry redirect target built from the redirect options, or null in local mode
     * (`--redirect-telemetry` not supplied). The four endpoints derive from the base host and the
     * known stack ports; per-signal overrides replace individual derived values.
     */
    @get:JsonIgnore
    val resolvedTelemetryRedirect: TelemetryRedirect?
        get() =
            redirectTelemetry?.let { host ->
                TelemetryRedirect.fromBaseHost(
                    baseHost = host,
                    metricsOverride = redirectMetricsEndpoint,
                    logsOverride = redirectLogsEndpoint,
                    tracesOverride = redirectTracesEndpoint,
                    profilesOverride = redirectProfilesEndpoint,
                )
            }

    /**
     * Resolved number of database instances: the namespaced `--db.count` when supplied, otherwise
     * the legacy `--db`/`--cassandra`/`-c` alias (or its default). Namespaced always wins.
     */
    @get:JsonIgnore
    val resolvedDbCount: Int get() = dbCount ?: dbInstances

    /**
     * Resolved number of application instances: the namespaced `--app.count` when supplied,
     * otherwise the legacy `--app`/`--stress`/`-s` alias (or its default). Namespaced always wins.
     */
    @get:JsonIgnore
    val resolvedAppCount: Int get() = appCount ?: stressInstances

    /**
     * Resolved database instance type: the namespaced `--db.instance-type` when supplied, otherwise
     * the legacy `--instance`/`-i` alias (or its default). Namespaced always wins.
     */
    @get:JsonIgnore
    val resolvedDbInstanceType: String get() = dbInstanceType ?: instanceType

    /**
     * Resolved application instance type: the namespaced `--app.instance-type` when supplied,
     * otherwise the legacy `--stress-instance`/`-si` alias (or its default). Namespaced always wins.
     */
    @get:JsonIgnore
    val resolvedAppInstanceType: String get() = appInstanceType ?: stressInstanceType

    override fun execute() {
        refuseUnavailableDestination()
        ManagedClusterCommands.bound(getKoin())?.let { return it.init(this) }
        validateParameters()
        prepareWorkspace(::refuseLiveInfrastructure)

        val clusterState = createClusterState()

        eventBus.emit(Event.Setup.InitializingDirectory)

        existingVpcId?.let { eventBus.emit(Event.Setup.ExistingVpc(it)) }

        extractResourceFiles()

        finish(clusterState)
    }

    /**
     * Readies the directory for a new cluster: with `--clean`, [refuseLive] runs first and then
     * `clean`; then any file a workspace would write, and a `bin/`, refuse. Nothing is written when
     * it throws.
     *
     * @param refuseLive throws while the cluster the state records still has infrastructure
     */
    internal fun prepareWorkspace(refuseLive: () -> Unit) {
        val holdsCluster = clusterStateManager.exists()
        if (clean) {
            refuseLive()
            eventBus.emit(Event.Setup.CleaningExistingConfig)
            // Execute Clean immediately with full lifecycle; a failed clean fails init. The binding the
            // executor wrote before init ran stays: a workspace's profile never changes.
            runNested(commandExecutor, Clean(keepBinding = true))
        }
        // With no state.json, clean removed only easy-db-lab's own files, so the others still refuse.
        if (!clean || !holdsCluster) checkExistingFiles(holdsCluster)
        // After the cleanup, which removes a bin/ that holds only easy-db-lab's wrappers.
        refuseExistingBin()
    }

    /** Reports the recorded cluster, then schedules `up` for `--up` or names the next step. */
    internal fun finish(clusterState: ClusterState) {
        clusterState.initConfig?.let { initConfig ->
            eventBus.emit(
                Event.Setup.WorkspaceInitialized(
                    dbInstances = initConfig.dbInstances,
                    instanceType = initConfig.instanceType,
                    stressInstances = initConfig.stressInstances,
                    region = clusterState.region(),
                ),
            )
        }

        if (start) {
            eventBus.emit(Event.Setup.ProvisioningInstances)
            // Schedule Up to run after Init's full lifecycle completes
            commandExecutor.schedule { Up().also { it.quiet = quiet } }
        } else {
            eventBus.emit(Event.Setup.InitNextSteps)
        }
    }

    /**
     * Refuses a destination `init` cannot use, before any check of the options and before the
     * workspace changes: a preview the gate does not name, or one whose `init` is not built yet.
     *
     * @throws CommandFailedException after the event that says why
     */
    private fun refuseUnavailableDestination() {
        val plugin = plugins.forType(profile.current().destination.kind)
        if (!previews.isEnabled(plugin)) {
            refuse(Event.Setup.DestinationNotEnabled(plugin.displayName, plugin.type, Constants.Environment.PREVIEW_DESTINATIONS))
        }
        if (!plugin.initAvailable) {
            refuse(Event.Setup.InitNotAvailable(plugin.displayName))
        }
    }

    private fun refuse(event: Event): Nothing {
        eventBus.emit(event)
        throw CommandFailedException(event.toDisplayString())
    }

    internal fun validateParameters() {
        require(!quiet || start) { "--quiet hides the output of the nodes 'up' brings up, so it needs --up" }
        require(resolvedDbCount > 0) { "Number of database instances must be positive" }
        require(resolvedAppCount >= 0) { "Number of application instances cannot be negative" }
        require(ebsSize > 0) { "EBS size must be positive" }
        require(ebsIops >= 0) { "EBS IOPS cannot be negative" }
        require(ebsThroughput >= 0) { "EBS throughput cannot be negative" }
        cidr?.let { CidrBlock(it) }?.let { block ->
            require(!block.overlapsK3sRanges()) {
                "CIDR $block overlaps K3s's pod range ${Constants.K3s.CLUSTER_CIDR} or service range " +
                    "${Constants.K3s.SERVICE_CIDR}; node and pod addresses would collide. Pick another block."
            }
        }
        require(azs.size <= Constants.Vpc.MAX_AVAILABILITY_ZONES) {
            "A cluster can use at most ${Constants.Vpc.MAX_AVAILABILITY_ZONES} availability zones, " +
                "because the VPC is split into ${Constants.Vpc.MAX_AVAILABILITY_ZONES} subnets; got ${azs.size}: " +
                azs.joinToString(",")
        }
        require(Regex(Constants.Observability.CLUSTER_NAME_PATTERN).matches(name)) {
            "Invalid cluster name '$name': a cluster name must match ${Constants.Observability.CLUSTER_NAME_PATTERN} " +
                "(start with a lowercase letter; then lowercase letters, digits or '-'; at most 40 characters)."
        }
        require(Regex(Constants.Observability.TENANT_PATTERN).matches(tenant)) {
            "Invalid tenant '$tenant': a tenant must match ${Constants.Observability.TENANT_PATTERN} " +
                "(start with a lowercase letter; then lowercase letters, digits, '_' or '-'; at most 63 characters)."
        }
        require(tenant != Constants.Observability.RESERVED_TENANT) {
            "Invalid tenant '$tenant': '${Constants.Observability.RESERVED_TENANT}' is reserved " +
                "(a Loki tenant with that name would collide with Loki's index path)."
        }
        resolvedTelemetryRedirect?.validate()?.let { offending ->
            require(offending.isEmpty()) {
                "Telemetry redirect endpoints are missing or malformed for: " +
                    "${offending.joinToString(", ")}. Fix the base host or the matching " +
                    "--redirect-*-endpoint override."
            }
        }
    }

    /**
     * Refuses a directory that holds files a workspace would write, apart from easy-db-lab's own
     * ([Clean.ownFiles]): the binding the executor has just written and the lock files never refuse.
     *
     * @throws CommandFailedException after [Event.Setup.InitError]
     */
    private fun checkExistingFiles(holdsCluster: Boolean) {
        val existingFiles =
            (Clean.filesToClean - Clean.ownFiles.toSet()).filter { context.workspaceFile(it).exists() } +
                Clean.directoriesToClean.filter { context.workspaceFile(it).exists() }.map { "$it/" }
        if (existingFiles.isNotEmpty()) refuse(Event.Setup.InitError(existingFiles, holdsCluster, context.activeProfile.name))
    }

    /**
     * `--clean` deletes `state.json`, the only local record of the cluster's VPC. Ask AWS first,
     * and refuse while the cluster still has resources: they would keep running with no workspace
     * pointing at them. Nothing has been deleted when this throws.
     */
    private fun refuseLiveInfrastructure() {
        val live = liveInfrastructure.find() ?: return
        eventBus.emit(
            Event.Setup.CleanRefusedLiveInfrastructure(live.vpcId, live.instanceIds, live.nonInstanceResourceCount()),
        )
        throw CommandFailedException("The cluster in ${context.workingDirectory.absolutePath} still has infrastructure in ${live.vpcId}")
    }

    /**
     * Refuses a directory that already has a `bin/`, before anything is written. The workspace
     * `bin/` holds easy-db-lab's tool wrappers, and this is what keeps a source checkout or a
     * project directory from being used as a workspace.
     *
     * @throws CommandFailedException after reporting [Event.Setup.WorkspaceHasBinDirectory]
     */
    private fun refuseExistingBin() {
        if (!context.workspaceFile(Constants.ToolWrappers.DIRECTORY).exists()) return
        eventBus.emit(Event.Setup.WorkspaceHasBinDirectory(context.workingDirectory.absolutePath))
        throw CommandFailedException("${context.workingDirectory.absolutePath} already has a bin/")
    }

    /**
     * Builds the [InitConfig] recorded in the cluster state from this command's resolved options.
     * Encapsulates the transformation logic in a single location.
     *
     * Architectures are derived from each group's resolved instance type and passed in, rather
     * than read from a user flag — the architecture is a property of the instance type.
     *
     * @param dbArch Architecture derived from the resolved database instance type
     * @param appArch Architecture derived from the resolved application instance type
     * @param controlArch Architecture derived from the control instance type
     * @return A new InitConfig with values from this command
     */
    private fun toInitConfig(
        dbArch: Arch,
        appArch: Arch,
        controlArch: Arch,
    ): InitConfig =
        InitConfig(
            dbInstances = resolvedDbCount,
            stressInstances = resolvedAppCount,
            instanceType = resolvedDbInstanceType,
            stressInstanceType = resolvedAppInstanceType,
            azs = azs,
            name = name,
            open = open == true,
            controlInstances = 1,
            controlInstanceType = DEFAULT_CONTROL_INSTANCE_TYPE,
            tags = tags,
            dbArch = dbArch.name,
            appArch = appArch.name,
            controlArch = controlArch.name,
            cidr = cidr,
            cni = cni,
            telemetryRedirect = resolvedTelemetryRedirect,
            tenant = tenant,
            target = targetInitConfig(),
        )

    /** The AWS settings of this `init`: the AMI, the database nodes' EBS volume, EMR and OpenSearch. */
    private fun targetInitConfig(): TargetInitConfig =
        AwsInitConfig
            .Builder()
            .ami(ami)
            .ebs(type = ebsType, size = ebsSize, iops = ebsIops, throughput = ebsThroughput, optimized = ebsOptimized)
            .spark(
                enabled = spark.enable,
                masterInstanceType = spark.masterInstanceType,
                workerInstanceType = spark.workerInstanceType,
                workerCount = spark.workerCount,
                releaseLabel = spark.releaseLabel,
            ).opensearch(
                enabled = opensearch.enable,
                instanceType = opensearch.instanceType,
                instanceCount = opensearch.instanceCount,
                version = opensearch.version,
                ebsSize = opensearch.ebsSize,
            ).build()

    private fun createClusterState(): ClusterState {
        val state =
            ClusterState(
                name = name,
                initConfig =
                    toInitConfig(
                        dbArch = nodeArch(ServerType.Database, resolvedDbInstanceType),
                        appArch = nodeArch(ServerType.Stress, resolvedAppInstanceType),
                        controlArch = nodeArch(ServerType.Control, DEFAULT_CONTROL_INSTANCE_TYPE),
                    ),
                networkMode = if (profile.current().isTailscaleEnabled && !noTailscale) NetworkMode.Tailscale else NetworkMode.Socks,
                target = Target(profile.activeLocation()),
            ).apply {
                // Only a VPC the user gave with --vpc is recorded here; otherwise up creates one.
                existingVpcId?.let { vpc ->
                    vpcId = vpc
                    vpcSupplied = true
                }
            }
        // The executor bound the directory to the profile before init ran; a failed save keeps the binding.
        clusterStateManager.replace(state)
        return state
    }

    /**
     * Reads [instanceType] once, checks that a [serverType] node of it has a data disk (see
     * [DataDiskRequirement]), and returns its architecture. Every node type is checked, whatever
     * the node count, as the instance-storage-validation spec requires.
     *
     * The architecture comes from the type's EC2 `SupportedArchitectures` and fails fast (before
     * any provisioning) when the type is unknown in the region or its architectures do not resolve
     * to a single [Arch]: the architecture is never defaulted.
     */
    private fun nodeArch(
        serverType: ServerType,
        instanceType: String,
    ): Arch {
        val capabilities = ec2InstanceService.describeInstanceType(instanceType)
        DataDiskRequirement.check(serverType, instanceType, capabilities.hasInstanceStore, ebsConfigured = ebsType != "NONE")
        return Arch.fromEc2(capabilities.supportedArchitectures)
    }

    private fun extractResourceFiles() {
        eventBus.emit(Event.Setup.WritingSetupScript)
        extractResourceFile(Constants.Workspace.SETUP_INSTANCE_SCRIPT, Constants.Workspace.SETUP_INSTANCE_SCRIPT)
        // The OTel agent's JMX rules live in the workspace so an operator can edit them and push
        // them again with `setup-instances`, without a Gradle rebuild.
        extractResourceFile(
            "$CASSANDRA_RESOURCE_DIR/${Constants.Cassandra.JMX_RULES_FILE}",
            Constants.Cassandra.JMX_RULES_FILE,
        )
    }

    private fun extractResourceFile(
        resourceName: String,
        targetFileName: String,
    ) {
        this::class.java.getResourceAsStream(resourceName).use { stream ->
            requireNotNull(stream) { "Resource $resourceName not found" }
            // Into the workspace, which is not always the process working directory (Server, Repl).
            context.workspaceFileForWrite(targetFileName).outputStream().use { output -> stream.copyTo(output) }
        }
    }
}
