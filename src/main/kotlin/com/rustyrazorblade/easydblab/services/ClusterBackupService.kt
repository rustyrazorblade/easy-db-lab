package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.resolveDirInWorkspace
import com.rustyrazorblade.easydblab.common.resolveInWorkspaceForWrite
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.File
import java.nio.file.Path
import java.security.MessageDigest

/**
 * Service for backing up and restoring cluster configuration files to and from the object store.
 *
 * This service enables cluster state recovery by persisting configuration files
 * to the object store, allowing users to restore their cluster when using the --vpc-id flag
 * to reconnect to an existing cluster.
 *
 * Backed up files, under the cluster's prefix in the account bucket ([ClusterStoragePath.from]):
 * - kubeconfig: config/kubeconfig
 * - k8s manifests: config/k8s/
 * - cassandra.patch.yaml: config/cassandra.patch.yaml
 * - env.sh: config/env.sh
 * - environment.sh: config/environment.sh
 * - setup_instance.sh: config/setup_instance.sh
 * - state.json: config/state.json
 */
interface ClusterBackupService {
    /**
     * Backs up all cluster configuration to S3.
     *
     * @param workingDirectory The local working directory containing config files
     * @param clusterState The cluster state containing S3 bucket configuration
     * @return Result indicating success or failure
     */
    fun backupAll(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<BackupResult>

    /**
     * Restores all cluster configuration from S3.
     *
     * @param workingDirectory The local working directory to restore files to
     * @param clusterState The cluster state containing S3 bucket configuration
     * @return Result indicating success or failure
     */
    fun restoreAll(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<RestoreResult>

    /**
     * Restores every backed-up file except `state.json`. A VPC restore reads the backed-up state with
     * [downloadState], checks it, and saves it into the workspace itself, so the state it checked is
     * the state the workspace holds.
     *
     * @param workingDirectory The local working directory to restore files to
     * @param clusterState The cluster state containing S3 bucket configuration
     * @return the restored targets, which never include [BackupTarget.STATE_JSON]
     */
    fun restoreAllExceptState(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<RestoreResult>

    /**
     * Downloads the backed-up `state.json` alone to [destination], a file outside the workspace, so a
     * restore can check it before it writes anything into the workspace.
     *
     * @param clusterState The cluster state containing S3 bucket configuration
     * @param destination the file to write, which is replaced
     * @return the URI of the backed-up `state.json`, or null when the backup holds none
     */
    fun downloadState(
        clusterState: ClusterState,
        destination: Path,
    ): Result<String?>

    /**
     * Backs up the kubeconfig file to S3.
     *
     * @param localPath Path to the local kubeconfig file
     * @param clusterState The cluster state containing S3 bucket configuration
     * @return Result indicating success or failure
     */
    fun backupKubeconfig(
        localPath: Path,
        clusterState: ClusterState,
    ): Result<Unit>

    /**
     * Performs incremental backup - only uploads files whose hashes have changed.
     * Compares current file hashes against stored hashes in ClusterState.backupHashes.
     *
     * @param workingDirectory The local working directory containing config files
     * @param clusterState The cluster state containing S3 bucket and stored hashes
     * @return Result with details of what was backed up, including updated hashes
     */
    fun backupChanged(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<IncrementalBackupResult>
}

/**
 * Result of a backup operation.
 *
 * @property successfulTargets Set of BackupTargets that were successfully backed up
 * @property filesBackedUp Total number of files backed up (including directory contents)
 */
data class BackupResult(
    val successfulTargets: Set<BackupTarget> = emptySet(),
    val filesBackedUp: Int = 0,
) {
    /** Returns true if the specified target was successfully backed up. */
    fun isBackedUp(target: BackupTarget): Boolean = target in successfulTargets

    /** Returns true if any files were backed up. */
    fun hasBackups(): Boolean = filesBackedUp > 0
}

/**
 * Result of a restore operation.
 *
 * @property successfulTargets Set of BackupTargets that were successfully restored
 * @property filesRestored Total number of files restored (including directory contents)
 */
data class RestoreResult(
    val successfulTargets: Set<BackupTarget> = emptySet(),
    val filesRestored: Int = 0,
) {
    /** Returns true if the specified target was successfully restored. */
    fun isRestored(target: BackupTarget): Boolean = target in successfulTargets

    /** Returns true if any files were restored. */
    fun hasRestores(): Boolean = filesRestored > 0
}

/**
 * Enumeration of backup targets with their local paths, storage path mappings, and metadata.
 * This is the single source of truth for all backup/restore operations.
 *
 * @property localPath The relative path from the working directory
 * @property isDirectory True if this target is a directory, false if it's a file
 * @property pathProvider Lambda that returns the storage path for this target given the cluster's root path
 * @property displayName Human-readable name for logging and user output
 */
enum class BackupTarget(
    val localPath: String,
    val isDirectory: Boolean,
    val pathProvider: (ClusterStoragePath) -> ClusterStoragePath,
    val displayName: String,
) {
    STATE_JSON("state.json", false, { it.stateJson() }, "Cluster state"),
    KUBECONFIG("kubeconfig", false, { it.kubeconfig() }, "Kubeconfig"),
    K8S_MANIFESTS("k8s", true, { it.k8s() }, "K8s manifests"),
    CASSANDRA_PATCH("cassandra.patch.yaml", false, { it.cassandraPatch() }, "Cassandra patch"),
    ENV_SCRIPT("env.sh", false, { it.envScript() }, "Env script"),
    ENVIRONMENT_SCRIPT("environment.sh", false, { it.environmentScript() }, "Environment script"),
    SETUP_INSTANCE_SCRIPT("setup_instance.sh", false, { it.setupInstanceScript() }, "Setup instance script"),
}

/**
 * Result of an incremental backup operation.
 *
 * @property filesChecked Total number of backup targets checked
 * @property filesUploaded Number of files/directories uploaded (changed since last backup)
 * @property filesSkipped Number of files/directories skipped (unchanged)
 * @property updatedHashes Map of BackupTarget name to new SHA-256 hash for uploaded files
 */
data class IncrementalBackupResult(
    val filesChecked: Int,
    val filesUploaded: Int,
    val filesSkipped: Int,
    val updatedHashes: Map<String, String>,
)

/**
 * Default implementation of ClusterBackupService over [ObjectStoreFiles].
 *
 * @property files The file and directory operations on the object store
 */
class DefaultClusterBackupService(
    private val files: ObjectStoreFiles,
    private val eventBus: EventBus,
) : ClusterBackupService {
    override fun backupAll(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<BackupResult> =
        runCatching {
            validateStorageBucket(clusterState)
            val storageRoot = ClusterStoragePath.from(clusterState)
            val successfulTargets = mutableSetOf<BackupTarget>()
            var filesBackedUp = 0

            for (target in BackupTarget.entries) {
                val localFile = File(workingDirectory, target.localPath)
                val existsAndValid =
                    if (target.isDirectory) {
                        localFile.exists() && localFile.isDirectory
                    } else {
                        localFile.exists()
                    }

                if (!existsAndValid) {
                    continue
                }

                val remotePath = target.pathProvider(storageRoot)
                if (target.isDirectory) {
                    val uploadResult = files.uploadDirectory(localFile.toPath(), remotePath, showProgress = true)
                    filesBackedUp += uploadResult.files
                } else {
                    files.uploadFile(localFile, remotePath, showProgress = true)
                    filesBackedUp++
                }
                eventBus.emit(Event.Backup.ConfigBackedUp(target.displayName, files.uriOf(remotePath)))
                successfulTargets.add(target)
            }

            BackupResult(successfulTargets, filesBackedUp)
        }

    override fun restoreAll(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<RestoreResult> = restore(workingDirectory, clusterState, BackupTarget.entries)

    override fun restoreAllExceptState(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<RestoreResult> = restore(workingDirectory, clusterState, BackupTarget.entries - BackupTarget.STATE_JSON)

    private fun restore(
        workingDirectory: String,
        clusterState: ClusterState,
        targets: List<BackupTarget>,
    ): Result<RestoreResult> =
        runCatching {
            validateStorageBucket(clusterState)
            val storageRoot = ClusterStoragePath.from(clusterState)
            val successfulTargets = mutableSetOf<BackupTarget>()
            var filesRestored = 0

            for (target in targets) {
                val remotePath = target.pathProvider(storageRoot)
                val existsInStore =
                    if (target.isDirectory) {
                        files.directoryExists(remotePath)
                    } else {
                        files.fileExists(remotePath)
                    }

                if (!existsInStore) {
                    continue
                }

                // Resolved through the workspace guard: a restored `k8s` (or a file) that is a link
                // to outside the workspace is refused or replaced, never written through.
                val workspace = File(workingDirectory)
                val localPath =
                    if (target.isDirectory) {
                        resolveDirInWorkspace(workspace, target.localPath)
                    } else {
                        resolveInWorkspaceForWrite(workspace, target.localPath)
                    }.toPath()
                if (target.isDirectory) {
                    files.downloadDirectory(remotePath, localPath, showProgress = true)
                    val localDir = localPath.toFile()
                    if (localDir.exists()) {
                        filesRestored += localDir.walkTopDown().filter { it.isFile }.count()
                    }
                } else {
                    files.downloadFile(remotePath, localPath, showProgress = true)
                    filesRestored++
                }
                eventBus.emit(Event.Backup.ConfigRestored(target.displayName, files.uriOf(remotePath)))
                successfulTargets.add(target)
            }

            RestoreResult(successfulTargets, filesRestored)
        }

    override fun downloadState(
        clusterState: ClusterState,
        destination: Path,
    ): Result<String?> =
        runCatching {
            validateStorageBucket(clusterState)
            val remotePath = BackupTarget.STATE_JSON.pathProvider(ClusterStoragePath.from(clusterState))
            if (files.fileExists(remotePath)) {
                files.downloadFile(remotePath, destination, showProgress = false)
                files.uriOf(remotePath)
            } else {
                null
            }
        }

    override fun backupKubeconfig(
        localPath: Path,
        clusterState: ClusterState,
    ): Result<Unit> =
        runCatching {
            validateStorageBucket(clusterState)

            val localFile = localPath.toFile()
            require(localFile.exists()) {
                "Kubeconfig file does not exist at: $localPath"
            }

            val remotePath = ClusterStoragePath.from(clusterState).kubeconfig()

            log.info { "Backing up kubeconfig to ${files.uriOf(remotePath)}" }
            files.uploadFile(localFile, remotePath, showProgress = true)

            eventBus.emit(Event.Backup.KubeconfigBackedUp(files.uriOf(remotePath)))
        }

    private fun validateStorageBucket(clusterState: ClusterState) {
        requireNotNull(clusterState.s3Bucket) {
            "Storage bucket not configured for cluster '${clusterState.name}'"
        }
    }

    override fun backupChanged(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<IncrementalBackupResult> =
        runCatching {
            validateStorageBucket(clusterState)

            val currentHashes = computeAllBackupHashes(workingDirectory)
            val storedHashes = clusterState.backupHashes
            val storageRoot = ClusterStoragePath.from(clusterState)

            val updatedHashes = mutableMapOf<String, String>()
            var filesUploaded = 0
            var filesSkipped = 0

            for (target in BackupTarget.entries) {
                val result = processBackupTarget(target, currentHashes, storedHashes, workingDirectory, storageRoot)
                when (result) {
                    BackupTargetResult.SkippedNoFile -> Unit
                    BackupTargetResult.SkippedUnchanged -> filesSkipped++
                    is BackupTargetResult.Uploaded -> {
                        updatedHashes[target.name] = result.hash
                        filesUploaded++
                    }
                }
            }

            IncrementalBackupResult(
                filesChecked = BackupTarget.entries.size,
                filesUploaded = filesUploaded,
                filesSkipped = filesSkipped,
                updatedHashes = updatedHashes,
            )
        }

    private fun processBackupTarget(
        target: BackupTarget,
        currentHashes: Map<BackupTarget, String?>,
        storedHashes: Map<String, String>,
        workingDirectory: String,
        storageRoot: ClusterStoragePath,
    ): BackupTargetResult {
        val currentHash = currentHashes[target]
        if (currentHash == null) {
            log.debug { "Skipping ${target.name}: file does not exist" }
            return BackupTargetResult.SkippedNoFile
        }
        val storedHash = storedHashes[target.name]
        if (currentHash == storedHash) {
            log.debug { "Skipping ${target.name}: hash unchanged" }
            return BackupTargetResult.SkippedUnchanged
        }
        uploadTarget(workingDirectory, target, storageRoot)
        log.info { "Backed up ${target.name} (hash changed)" }
        return BackupTargetResult.Uploaded(currentHash)
    }

    /**
     * Uploads a specific backup target to S3.
     */
    private fun uploadTarget(
        workingDirectory: String,
        target: BackupTarget,
        storageRoot: ClusterStoragePath,
    ) {
        val localPath = File(workingDirectory, target.localPath).toPath()
        val remotePath = target.pathProvider(storageRoot)

        if (target.isDirectory) {
            files.uploadDirectory(localPath, remotePath, showProgress = false)
        } else {
            files.uploadFile(localPath.toFile(), remotePath, showProgress = false)
        }
    }

    /**
     * Computes hashes for all backup targets.
     *
     * @param workingDirectory The working directory containing config files
     * @return Map of BackupTarget to SHA-256 hash (null if file doesn't exist)
     */
    private fun computeAllBackupHashes(workingDirectory: String): Map<BackupTarget, String?> =
        BackupTarget.entries.associateWith { target ->
            val file = File(workingDirectory, target.localPath)
            if (target.isDirectory) {
                computeDirectoryHash(file)
            } else {
                computeFileHash(file)
            }
        }

    /**
     * Computes SHA-256 hash of a single file.
     *
     * @param file The file to hash
     * @return Hex-encoded SHA-256 hash, or null if file doesn't exist
     */
    private fun computeFileHash(file: File): String? {
        if (!file.exists() || !file.isFile) return null

        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(HASH_BUFFER_SIZE)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Computes a deterministic SHA-256 hash of a directory.
     * The hash is based on sorted file paths and their content hashes.
     *
     * @param directory The directory to hash
     * @return Hex-encoded SHA-256 hash, or null if directory doesn't exist
     */
    private fun computeDirectoryHash(directory: File): String? {
        if (!directory.exists() || !directory.isDirectory) return null

        val digest = MessageDigest.getInstance("SHA-256")

        // Sort files for deterministic ordering
        directory
            .walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(directory).path to computeFileHash(it) }
            .sortedBy { it.first }
            .forEach { (path, hash) ->
                digest.update(path.toByteArray())
                digest.update((hash ?: "").toByteArray())
            }

        return digest
            .digest()
            .joinToString("") { "%02x".format(it) }
    }

    companion object {
        private val log = KotlinLogging.logger {}
        private const val HASH_BUFFER_SIZE = 8192
    }
}

private sealed class BackupTargetResult {
    data object SkippedNoFile : BackupTargetResult()

    data object SkippedUnchanged : BackupTargetResult()

    data class Uploaded(
        val hash: String,
    ) : BackupTargetResult()
}
