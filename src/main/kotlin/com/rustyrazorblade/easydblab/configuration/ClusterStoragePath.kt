package com.rustyrazorblade.easydblab.configuration

/**
 * Immutable, provider-neutral object storage path, following java.nio.file.Path patterns: a
 * bucket (or container) and the key under it, with no URI scheme. The object store adapter
 * renders it as a URI (`ObjectStore.uriOf`); nothing here knows which cloud stores it.
 *
 * All clusters within an account share a single bucket, with each cluster's data isolated under a
 * cluster-specific prefix (clusters/<name>-<id>/). Within each cluster prefix, paths are organized
 * by technology subdirectories (cassandra/, clickhouse/, spark/). Observability data (traces,
 * profiles, metrics, logs, annotations) does not live here; it lives under the tool-named roots
 * (`mimir/`, `loki/`, `tempo/`, `pyroscope/`, `grafana/`) in the same bucket, laid out by
 * [ObservabilityStore].
 *
 * Example usage:
 * ```
 * val path = ClusterStoragePath.from(clusterState)
 * val scriptPath = path.spark().resolve("bootstrap-otel.sh")
 * println(scriptPath) // my-account-bucket/clusters/mycluster-abc123/spark/bootstrap-otel.sh
 * objectStore.put(localFile, scriptPath)
 * ```
 *
 * @property bucket The bucket or container name.
 * @property segments The path segments after the bucket (immutable list).
 */
data class ClusterStoragePath(
    val bucket: String,
    private val segments: List<String> = emptyList(),
) {
    companion object {
        internal const val CASSANDRA_DIR = "cassandra"
        internal const val CLICKHOUSE_DIR = "clickhouse"
        internal const val SPARK_DIR = "spark"
        internal const val BACKUPS_DIR = "backups"
        internal const val LOGS_DIR = "logs"
        internal const val DATA_DIR = "data"
        internal const val STATE_JSON_FILE = "state.json"
        internal const val KUBECONFIG_FILE = "kubeconfig"
        internal const val K8S_DIR = "k8s"
        internal const val CONFIG_DIR = "config"
        internal const val CASSANDRA_PATCH_FILE = "cassandra.patch.yaml"
        internal const val ENV_SCRIPT_FILE = "env.sh"
        internal const val ENVIRONMENT_FILE = "environment.sh"
        internal const val SETUP_INSTANCE_FILE = "setup_instance.sh"
        internal const val KIT_BACKUPS_SUFFIX = "-backups"
        internal const val CASSANDRA_BUILDS_DIR = "cassandra-builds"
        internal const val DOWNLOAD_CACHE_DIR = "download-cache"

        /**
         * The path of a cluster's prefix within the account bucket.
         *
         * @throws IllegalStateException if the cluster has no account bucket yet
         */
        fun from(clusterState: ClusterState): ClusterStoragePath {
            val bucket =
                clusterState.s3Bucket
                    ?: error("Storage bucket not configured for cluster '${clusterState.name}'. Run 'easy-db-lab up' first.")
            return ClusterStoragePath(bucket, clusterState.clusterPrefix().split("/"))
        }

        /** The root of [bucket]. */
        fun root(bucket: String): ClusterStoragePath = ClusterStoragePath(bucket)

        /**
         * The path of [key] in [bucket], with empty segments dropped. Used to rebuild a path from
         * the key a list operation returns.
         */
        fun fromKey(
            bucket: String,
            key: String,
        ): ClusterStoragePath = ClusterStoragePath(bucket, key.split("/").filter { it.isNotBlank() })

        /**
         * Root path for the backups of the kit [kitName] in the account bucket, `<kit>-backups`,
         * decoupled from any cluster lifecycle: a backup outlives the cluster that made it.
         */
        fun kitBackupsRoot(
            accountBucket: String,
            kitName: String,
        ): ClusterStoragePath = root(accountBucket).resolve("$kitName$KIT_BACKUPS_SUFFIX")

        /**
         * Root path for locally-produced Cassandra builds in the account bucket.
         *
         * Account-level rather than per-cluster: a build is made before any cluster exists, and is
         * installed onto whichever clusters the profile later brings up.
         */
        fun cassandraBuildsRoot(accountBucket: String): ClusterStoragePath = root(accountBucket).resolve(CASSANDRA_BUILDS_DIR)

        /**
         * Root of the account's download cache: immutable downloads (Apache releases, AxonOps
         * packages) that every node of every cluster of the profile reads before the origin.
         */
        fun downloadCacheRoot(accountBucket: String): ClusterStoragePath = root(accountBucket).resolve(DOWNLOAD_CACHE_DIR)
    }

    /**
     * A new path with [path] appended. Follows java.nio.file.Path.resolve() semantics: a segment
     * holding slashes is split, and empty segments are dropped, so `resolve("a").resolve("b")`
     * equals `resolve("a/b")`.
     */
    fun resolve(path: String): ClusterStoragePath = copy(segments = segments + path.split("/").filter { it.isNotBlank() })

    /** The parent path, or null at the bucket root. */
    fun getParent(): ClusterStoragePath? = if (segments.isEmpty()) null else copy(segments = segments.dropLast(1))

    /** The last segment, or null at the bucket root. */
    fun getFileName(): String? = segments.lastOrNull()

    /** `bucket/key`, or `bucket` at the root; no URI scheme. */
    override fun toString(): String = if (segments.isEmpty()) bucket else "$bucket/${getKey()}"

    /** The key: the path after the bucket name. */
    fun getKey(): String = segments.joinToString("/")

    // ── Technology-specific path helpers ───────────────────────────────────────

    /** Path for Cassandra data and backups. */
    fun cassandra(): ClusterStoragePath = resolve(CASSANDRA_DIR)

    /** Path for ClickHouse data. */
    fun clickhouse(): ClusterStoragePath = resolve(CLICKHOUSE_DIR)

    /** Path for Spark JARs and data. */
    fun spark(): ClusterStoragePath = resolve(SPARK_DIR)

    /** Path for backups. */
    fun backups(): ClusterStoragePath = resolve(BACKUPS_DIR)

    /** Path for log aggregation. */
    fun logs(): ClusterStoragePath = resolve(LOGS_DIR)

    /** Path for general data storage. */
    fun data(): ClusterStoragePath = resolve(DATA_DIR)

    // ── Config file path helpers ────────────────────────────────────────────────

    /** Path for K3s kubeconfig file. */
    fun kubeconfig(): ClusterStoragePath = resolve(CONFIG_DIR).resolve(KUBECONFIG_FILE)

    /** Path for Kubernetes manifests directory. */
    fun k8s(): ClusterStoragePath = resolve(CONFIG_DIR).resolve(K8S_DIR)

    /** Path for cluster configuration files directory. */
    fun config(): ClusterStoragePath = resolve(CONFIG_DIR)

    /** Path for Cassandra patch configuration file. */
    fun cassandraPatch(): ClusterStoragePath = resolve(CONFIG_DIR).resolve(CASSANDRA_PATCH_FILE)

    /** Path for env.sh (main environment script with SSH aliases, kubectl, etc.). */
    fun envScript(): ClusterStoragePath = resolve(CONFIG_DIR).resolve(ENV_SCRIPT_FILE)

    /** Path for environment.sh (stress environment variables). */
    fun environmentScript(): ClusterStoragePath = resolve(CONFIG_DIR).resolve(ENVIRONMENT_FILE)

    /** Path for setup_instance.sh file. */
    fun setupInstanceScript(): ClusterStoragePath = resolve(CONFIG_DIR).resolve(SETUP_INSTANCE_FILE)

    /** Path for state.json file. */
    fun stateJson(): ClusterStoragePath = resolve(CONFIG_DIR).resolve(STATE_JSON_FILE)
}
