@file:UseSerializers(InstantIsoSerializer::class)

package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.Instant
import java.util.UUID

/**
 * Tracking state across multiple commands
 */
const val CLUSTER_STATE = "state.json"

/**
 * Where an installed Cassandra version came from. The resolver picks one per install, and
 * `cassandra list` shows it, so a later reinstall or node replacement fetches the same build.
 */
@Serializable
enum class CassandraSource {
    /** An Apache release from dlcdn, with the archive as fallback. */
    ASF,

    /** A branch build from the cassandra-builds `nightly` release. */
    CASSANDRA_BUILDS,

    /** A build uploaded by `cassandra build` to the account bucket's catalog. */
    BUILD_CATALOG,

    /** A named build declared in the profile's `cassandra_versions/` directory. */
    PROFILE,

    /** A tarball URL given with `--url`. */
    URL,

    /** A git repository built on the node, from `--url` with `--branch`. */
    GIT,
}

/**
 * The record of one Cassandra version installed on a node: everything needed to install it again
 * without resolving the name a second time (node replacement, `--reinstall`).
 *
 * @property url the tarball or git URL, with any credentials redacted
 * @property javaSupported the JDKs this version runs on; [java] is one of them
 */
@Serializable
data class InstalledVersion(
    val version: String = "",
    val java: String = "",
    val javaSupported: List<String> = emptyList(),
    val python: String = "",
    val source: CassandraSource = CassandraSource.URL,
    val url: String = "",
    val branch: String? = null,
    val antFlags: String? = null,
)

/**
 * A db node's Cassandra state: the active [version] and its JDK, and every version installed on
 * the node keyed by name. An empty [version] means no version is active yet.
 */
@Serializable
data class NodeState(
    var version: String = "",
    var javaVersion: String = "",
    var installed: MutableMap<String, InstalledVersion> = mutableMapOf(),
)

/**
 * Represents host information for a single instance in the cluster
 */
@Serializable
data class ClusterHost(
    val publicIp: String,
    val privateIp: String,
    val alias: String,
    val availabilityZone: String,
    val instanceId: String = "",
) {
    /** Converts to the legacy [Host] type used by SSH/remote operations. */
    fun toHost(): Host =
        Host(
            public = publicIp,
            private = privateIp,
            alias = alias,
            availabilityZone = availabilityZone,
            instanceId = instanceId,
        )
}

/**
 * Infrastructure status tracking
 */
@Serializable
enum class InfrastructureStatus {
    UP,
    DOWN,
    UNKNOWN,
}

/**
 * Container Network Interface (CNI) selection for the K3s pod network.
 *
 * The datapath is mutually exclusive by construction — a cluster runs exactly one CNI.
 * [Cilium] is the default: Cilium in ENI IPAM native-routing mode, where pods receive
 * VPC-routable secondary IPs so cross-AZ traffic is routed by the VPC without encapsulation.
 * [Flannel] selects K3s's built-in VXLAN-overlay CNI instead (`--cni=flannel`). A saved state
 * that records no CNI predates Cilium and is read as [Flannel]. Modeled as an enum rather
 * than a boolean so future datapaths can be added without another flag.
 */
@Serializable
enum class CniMode {
    Cilium,
    Flannel,
}

/**
 * The managed Spark cluster a cluster runs its Spark jobs on (EMR on AWS), as `state.json` records it
 * in the target's infrastructure (`target.infrastructure.emrCluster` on AWS). The name is neutral so a
 * second provider's Spark cluster fits it.
 */
@Serializable
data class SparkClusterState(
    val clusterId: String,
    val clusterName: String,
    val masterPublicDns: String? = null,
    val state: String = "STARTING",
)

/**
 * OpenSearch domain state tracking for AWS-managed OpenSearch
 */
@Serializable
data class OpenSearchClusterState(
    val domainName: String,
    val domainId: String,
    val endpoint: String? = null,
    val dashboardsEndpoint: String? = null,
    val state: String = "Creating",
)

/**
 * The network resource ids `up` created for a cluster, kept for cleanup and tracking. The region is
 * not here: the cluster's region is stored once, in [Target.location].
 */
@Serializable
data class InfrastructureState(
    val vpcId: String,
    val subnetIds: List<String> = emptyList(),
    val securityGroupId: String? = null,
    val internetGatewayId: String? = null,
    val routeTableId: String? = null,
)

/**
 * The signals a pre-teardown save has already put in S3 and that must not be saved again.
 *
 * Only [TailSignal.LOGS] and [TailSignal.METRICS] are ever recorded, each the moment its flush
 * succeeds: those flushes leave Loki and Mimir stopped and cannot run twice. A `down` re-run after
 * an interrupted or failed save skips them and saves the rest again. `up` clears the record, since
 * the backends it starts take data the record does not cover.
 *
 * [saveCompletedAt] is set once every signal of a save succeeded. The infrastructure teardown starts
 * right after it, and no operation but `down` is supported on the cluster from then on, so the
 * record cannot go stale: a `down` re-run after a teardown that failed part-way skips the whole save,
 * without the SOCKS tunnel to a control node that may be gone, and goes straight to the teardown.
 *
 * @property signals each recorded signal and when its save finished.
 * @property saveCompletedAt when a save of every signal succeeded, or null while any signal is unsaved.
 */
@Serializable
data class TailFlushRecord(
    val signals: Map<TailSignal, SavedSignal> = emptyMap(),
    val saveCompletedAt: Instant? = null,
)

/**
 * One signal a pre-teardown save put in S3.
 *
 * @property completedAt when its flush finished.
 */
@Serializable
data class SavedSignal(
    val completedAt: Instant,
)

/**
 * Configuration from the `init` command, kept for the life of the cluster.
 *
 * These are the settings every target has: node counts, instance types, tags, network and
 * observability choices. The settings only one target has are in [target]; only that target's
 * adapter reads them. [target] is required, so this class names no target. Every other field has a
 * default, so a state file written before a field existed still loads.
 *
 * In `state.json` the [target] fields sit under `initConfig.target`, tagged with the target's `type`;
 * each target module registers its subclass in the serializers module `ClusterStateManager` takes.
 * The region is not here: it is stored once, in [Target.location].
 */
@Serializable
data class InitConfig(
    val dbInstances: Int = 3,
    val stressInstances: Int = 0,
    val instanceType: String = Constants.InstanceTypes.DB,
    val stressInstanceType: String = Constants.InstanceTypes.APP,
    val azs: List<String> = listOf(),
    val name: String = "cluster",
    val open: Boolean = false,
    val controlInstances: Int = 1,
    val controlInstanceType: String = Constants.InstanceTypes.CONTROL,
    val tags: Map<String, String> = mapOf(),
    val dbArch: String = "AMD64",
    val appArch: String = "AMD64",
    val controlArch: String = "AMD64",
    val cidr: String? = null,
    val cni: CniMode = CniMode.Cilium,
    // Life-of-cluster telemetry redirect target. Null means local mode (the unchanged default):
    // the cluster stands up its own observability backends. Non-null means all four signals ship
    // to the external stack these endpoints describe and no local backends are stood up.
    val telemetryRedirect: TelemetryRedirect? = null,
    // The observability tenant the cluster's data belongs to. Fixed at init; a state file written
    // before tenants existed has no field and reads as the default tenant.
    val tenant: String = Constants.Observability.DEFAULT_TENANT,
    val target: TargetInitConfig,
)

/**
 * The init settings only one target has, such as the AMI and EBS volume of an AWS cluster.
 *
 * Open, so each target adds its own subclass beside its adapter (`configuration/aws/AwsInitConfig`)
 * and registers it under the `type` discriminator. Neutral code holds one and never reads into it;
 * [kind] names the target in an error. A subclass has no property named `type`.
 */
interface TargetInitConfig {
    /** The target these settings are for, such as `aws`. */
    val kind: String
}

/**
 * Pure data class representing cluster state.
 * Persistence is handled by ClusterStateManager.
 *
 * `state.json` holds only the constructor properties. The derived values below (`getAllInstanceIds`,
 * `getControlHost`, `isInfrastructureUp`) are functions and are never written.
 */
@Serializable
data class ClusterState(
    var name: String,
    // if we fire up a new node and just tell it to go, it should use all the defaults
    var default: NodeState = NodeState(),
    // we also have a per-node mapping that lets us override, per node
    var nodes: MutableMap<Alias, NodeState> = mutableMapOf(),
    // Configuration from Init command
    var initConfig: InitConfig? = null,
    // Where the cluster lives, recorded by `init`; null only on a state built in memory with no target
    var target: Target? = null,
    // Unique cluster identifier
    var clusterId: String = UUID.randomUUID().toString(),
    // Timestamps for lifecycle tracking
    var createdAt: Instant = Instant.now(),
    var lastAccessedAt: Instant = Instant.now(),
    // Infrastructure status tracking
    var infrastructureStatus: InfrastructureStatus = InfrastructureStatus.UNKNOWN,
    // All hosts in the cluster by server type
    var hosts: Map<ServerType, List<ClusterHost>> = emptyMap(),
    // S3 bucket for this environment (the profile's account bucket, AwsDestination.accountBucket)
    var s3Bucket: String? = null,
    // Region of the account bucket, recorded by `up`; it need not be the cluster's region
    var accountBucketRegion: String = "",
    // Per-cluster data bucket for ClickHouse data and CloudWatch metrics
    var dataBucket: String = "",
    // SHA-256 hashes of backed-up configuration files for incremental backup
    // Maps BackupTarget enum name to hex-encoded hash
    var backupHashes: Map<String, String> = emptyMap(),
    // Tailscale auth key ID for cleanup on teardown
    var tailscaleAuthKeyId: String? = null,
    // Tailnet node ID of the control node, recorded by `tailscale start` so `down` deletes exactly
    // this cluster's device (every cluster's control node registers under the same hostname)
    var tailscaleDeviceId: String? = null,
    // Counter for stress job naming and port assignment
    var stressJobCounter: Int = 0,
    // How this machine reaches the cluster, recorded by `init`: only Socks uses the SOCKS tunnel.
    // ClusterStateManager.load() reads a state from before this field from its old tailscaleActive.
    var networkMode: NetworkMode = NetworkMode.Socks,
    // Names of kits that are currently started (K8s kits + EC2 services like cassandra)
    var runningKits: Set<String> = emptySet(),
    // The signals a pre-teardown save already put in S3, so a re-run of `down` skips them; cleared by `up`
    var tailFlush: TailFlushRecord? = null,
    // Set by `up` just before it starts the observability deploy, never cleared: from then on a Loki,
    // Mimir or Tempo may hold data, so `down` must save the tail or stop. Unset means no backend ever ran.
    var observabilityDeployStarted: Boolean = false,
) {
    /**
     * Update hosts
     */
    fun updateHosts(hosts: Map<ServerType, List<ClusterHost>>) {
        this.hosts = hosts
        this.lastAccessedAt = Instant.now()
    }

    /**
     * The target `init` recorded.
     * @throws IllegalStateException when the state records none, naming the command to run
     */
    fun requireTarget(): Target = checkNotNull(target) { "The cluster state records no target. Run 'init' in this workspace first." }

    /**
     * The cluster's region, from [Target.location], the only place it is stored.
     * @throws IllegalStateException when the state records no target, or its location has no region
     */
    fun region(): String {
        val location = requireTarget().location
        return checkNotNull(location.region) { "The cluster's location ($location) has no region." }
    }

    /**
     * The cluster's region, or empty when the state records no target or its location has no region.
     * For a value that fills a template or a variable list, where the state may not have a cluster
     * yet. A command that runs in a workspace with a `state.json` always has a target, because
     * `WorkspaceTargetCheck` refuses one that has none. Use [region] where a missing region is an error.
     */
    fun regionOrEmpty(): String =
        target
            ?.location
            ?.region
            .orEmpty()

    /** [Target.infrastructure] replaced by [change] of the current one, keeping the profile and location. */
    fun updateInfrastructure(change: (Infrastructure?) -> Infrastructure?) {
        val current = requireTarget()
        this.target = current.copy(infrastructure = change(current.infrastructure))
        this.lastAccessedAt = Instant.now()
    }

    /**
     * Update Tailscale auth key ID for cleanup on teardown
     */
    fun updateTailscaleAuthKeyId(keyId: String?) {
        this.tailscaleAuthKeyId = keyId
        this.lastAccessedAt = Instant.now()
    }

    /**
     * Mark infrastructure as UP. The backends `up` starts take data a recorded tail save does not
     * cover, so the record is cleared and the next `down` saves every signal again.
     */
    fun markInfrastructureUp() {
        this.infrastructureStatus = InfrastructureStatus.UP
        this.tailFlush = null
        this.lastAccessedAt = Instant.now()
    }

    /**
     * Mark infrastructure as DOWN
     */
    fun markInfrastructureDown() {
        this.infrastructureStatus = InfrastructureStatus.DOWN
        this.lastAccessedAt = Instant.now()
    }

    /** Returns the cluster prefix path for S3: "clusters/{name}-{clusterId}". No trailing slash. */
    fun clusterPrefix(): String = "${Constants.ObjectStorage.CLUSTERS_PREFIX}/$name-$clusterId"

    /**
     * The observability tenant this cluster's data belongs to. A state with no init configuration,
     * or one written before tenants existed, belongs to the default tenant.
     *
     * @throws IllegalStateException if state.json holds a tenant that breaks
     *   [Constants.Observability.TENANT_PATTERN] or is [Constants.Observability.RESERVED_TENANT].
     *   `init` checks it, but the value goes into JVM options
     *   and S3 keys, so a hand-edited one is refused here too.
     */
    fun tenant(): String {
        val tenant = initConfig?.tenant ?: Constants.Observability.DEFAULT_TENANT
        check(Regex(Constants.Observability.TENANT_PATTERN).matches(tenant)) {
            "Invalid tenant '$tenant' in state.json: a tenant must match ${Constants.Observability.TENANT_PATTERN}"
        }
        check(tenant != Constants.Observability.RESERVED_TENANT) {
            "Invalid tenant '$tenant' in state.json: '${Constants.Observability.RESERVED_TENANT}' is reserved"
        }
        return tenant
    }

    /** Returns the S3 metrics config ID: "edl-{name}-{clusterId}", truncated to API limit. */
    fun metricsConfigId(): String = "edl-$name-$clusterId".take(Constants.ObjectStorage.MAX_METRICS_CONFIG_ID_LENGTH)

    /** Returns the per-cluster data bucket name: "easy-db-lab-data-{clusterId}". */
    fun dataBucketName(): String = "${Constants.ObjectStorage.DATA_BUCKET_PREFIX}$clusterId"

    /** Returns the unique cluster label for OTel metric tagging: "{name}-{clusterId}". */
    fun clusterLabelName(): String = "$name-$clusterId"

    /** Returns all instance IDs across all host types (non-blank only). */
    fun getAllInstanceIds(): List<String> = hosts.values.flatten().mapNotNull { it.instanceId.takeIf { id -> id.isNotEmpty() } }

    /** Returns true when infrastructure status is UP. */
    fun isInfrastructureUp(): Boolean = infrastructureStatus == InfrastructureStatus.UP

    /** Returns the first control host, or null if none exists. */
    fun getControlHost(): ClusterHost? = hosts[ServerType.Control]?.firstOrNull()

    /** Returns hosts of [serverType] mapped to the legacy [Host] type. */
    fun getHosts(serverType: ServerType): List<Host> = hosts[serverType]?.map { it.toHost() } ?: emptyList()

    /**
     * Returns true when the stored hosts match [currentHosts] by alias and public IP.
     * Used to detect topology changes between runs.
     */
    fun validateHostsMatch(currentHosts: Map<ServerType, List<ClusterHost>>): Boolean {
        if (hosts.keys != currentHosts.keys) return false
        return hosts.all { (serverType, storedHosts) ->
            val current = currentHosts[serverType] ?: return false
            if (storedHosts.size != current.size) return false
            storedHosts.sortedBy { it.alias }.zip(current.sortedBy { it.alias }).all { (stored, curr) ->
                stored.alias == curr.alias && stored.publicIp == curr.publicIp
            }
        }
    }

    /**
     * This cluster's storage path in the account bucket.
     * @throws IllegalStateException if s3Bucket is not configured
     */
    fun storagePath(): ClusterStoragePath = ClusterStoragePath.from(this)
}
