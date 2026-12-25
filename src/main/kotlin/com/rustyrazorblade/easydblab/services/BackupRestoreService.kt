package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.common.deleteAfterFailure
import com.rustyrazorblade.easydblab.common.deleteWithoutFollowingLinks
import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.InfrastructureStatus
import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.aws.vpcId
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.providers.aws.VpcId
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.SerializationException
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Unified service for backup and restore operations.
 *
 * This service coordinates:
 * - Configuration file backup/restore to/from S3 (via ClusterBackupService)
 * - VPC-based restore by looking up the S3 bucket from VPC tags and downloading all state
 *
 * It serves as the single entry point for all backup/restore workflows,
 * ensuring consistent handling of file operations.
 */
interface BackupRestoreService {
    /**
     * Restores cluster state from a VPC ID.
     *
     * This performs a complete restoration:
     * 1. Looks up S3 bucket from VPC tags
     * 2. Reads the backed-up state.json outside the workspace and checks its location
     * 3. Downloads the other backed-up configuration files into the workspace
     * 4. Saves the checked state.json, under the active profile, into the workspace
     *
     * @param vpcId The VPC ID to restore from
     * @param workingDirectory The local directory to restore files to
     * @param force If true, overwrites existing state.json
     * @return Result containing the restoration details
     */
    fun restoreFromVpc(
        vpcId: VpcId,
        workingDirectory: String,
        force: Boolean = false,
    ): Result<VpcRestoreResult>

    /**
     * Backs up all cluster configuration files to S3.
     *
     * @param workingDirectory The local directory containing config files
     * @param clusterState The cluster state with S3 bucket configuration
     * @return Result containing backup details
     */
    fun backupAll(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<BackupResult>

    /**
     * Performs incremental backup - only uploads files that have changed.
     *
     * @param workingDirectory The local directory containing config files
     * @param clusterState The cluster state with S3 bucket and stored hashes
     * @return Result containing incremental backup details
     */
    fun backupChanged(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<IncrementalBackupResult>
}

/**
 * Result of restoring from a VPC ID.
 *
 * @property clusterState The restored cluster state
 * @property restoreResult The file restoration result
 */
data class VpcRestoreResult(
    val clusterState: ClusterState,
    val restoreResult: RestoreResult?,
)

/**
 * The profile of the user who runs a restore: its name, which the restore records in
 * `state.local.json`, where the name came from, which decides how a refusal says to choose another,
 * and its location, read from the profile at each call so a profile saved after startup is seen.
 *
 * @property active the active profile, resolved at start
 */
class RestoringProfile(
    val active: ActiveProfile,
    private val readLocation: () -> Location,
) {
    /** The active profile's name. */
    val name: String get() = active.name

    /** The active profile's location, read now. */
    fun location(): Location = readLocation()
}

/**
 * The backed-up `state.json` a VPC restore read and decoded before it wrote anything, and the URI it
 * was read from. The restore checks this state and saves this state, so the workspace holds what was
 * checked.
 */
private data class BackedUpState(
    val state: ClusterState,
    val uri: String,
)

/**
 * Default implementation of BackupRestoreService.
 *
 * Coordinates VpcService and ClusterBackupService to provide
 * unified backup/restore operations. A VPC restore also regenerates `sshConfig` and `env.sh` for
 * this machine, the tool wrappers and the network mode, so the restored workspace works without
 * `up`. `sshConfig` is never backed up: it names the SSH key and the SSH transport of the machine
 * that wrote it, which are the profile's of the machine that restores.
 *
 * A restore records this user's active profile in the workspace's `state.local.json` just before it
 * saves `state.json`: a profile name is local to one user, so the backup holds none. When the save
 * fails, the restore puts back the profile that a forced restore replaced, or deletes the new file
 * when there was none, so the workspace never holds a `state.json` without the profile that made it.
 * A forced restore into a workspace that already holds a `state.json` runs only with the profile that
 * workspace was set up with: a workspace's profile never changes, so any other, or a missing or
 * unreadable `state.local.json`, fails before the restore reads or writes anything.
 *
 * @param stateFormat the `state.json` format, to read the backed-up state before the restore
 *   writes anything
 * @param restoringProfile the profile of the user who restores
 */
class DefaultBackupRestoreService(
    private val vpcService: VpcService,
    private val clusterBackupService: ClusterBackupService,
    private val clusterStateManager: ClusterStateManager,
    private val eventBus: EventBus,
    private val clusterConfigurationService: ClusterConfigurationService,
    private val stateFormat: ClusterStateFormat,
    private val restoringProfile: RestoringProfile,
) : BackupRestoreService {
    override fun restoreFromVpc(
        vpcId: VpcId,
        workingDirectory: String,
        force: Boolean,
    ): Result<VpcRestoreResult> =
        runCatching {
            // Check if state.json already exists
            if (clusterStateManager.exists() && !force) {
                error(
                    "state.json already exists. Use --force to overwrite, or remove the file manually.\n" +
                        "Warning: Overwriting will lose any local configuration.",
                )
            }
            val localState = WorkspaceLocalStateFile(File(workingDirectory))
            // A forced restore over a workspace's cluster keeps the workspace's profile: it never changes.
            val workspaceBound = clusterStateManager.exists()
            if (workspaceBound) requireRestoringProfileIsBound(localState)

            // Step 1: Look up cluster info and S3 bucket from VPC tags
            log.info { "Looking up cluster info from VPC: $vpcId" }
            eventBus.emit(Event.Backup.ClusterLookup(vpcId))

            val vpcTags = vpcService.getVpcTags(vpcId)
            val clusterId =
                vpcTags[Constants.Vpc.CLUSTER_ID_TAG_KEY]
                    ?: error("VPC $vpcId is missing the ClusterId tag. This VPC was not created by easy-db-lab.")
            val clusterName = vpcTags[Constants.Vpc.NAME_TAG_KEY] ?: "recovered-cluster"
            val s3Bucket =
                vpcTags[Constants.Vpc.BUCKET_TAG_KEY]
                    ?: error("VPC $vpcId has no '${Constants.Vpc.BUCKET_TAG_KEY}' tag — cannot restore without S3 bucket.")

            eventBus.emit(Event.Backup.ClusterFound(clusterName, s3Bucket))

            // Step 2: Build minimal ClusterState to bootstrap the S3 restore
            val bootstrapState =
                ClusterState(
                    name = clusterName,
                    clusterId = clusterId,
                    s3Bucket = s3Bucket,
                    infrastructureStatus = InfrastructureStatus.UP,
                    target = Target(restoringProfile.location()),
                ).also { it.vpcId = vpcId }

            // Step 3: Read the backed-up state.json outside the workspace and check its location before
            // anything is written into the workspace. A refused restore never reports a start.
            val backedUp = backedUpState(bootstrapState)
            backedUp?.state?.requireTarget()?.let { requireActiveLocation(it, workspaceBound) }
            eventBus.emit(Event.Backup.RestoreStarting)
            val files = clusterBackupService.restoreAllExceptState(workingDirectory, bootstrapState).getOrThrow()

            // Step 4: Record the active profile for this workspace, then save the state that was
            // checked, or the bootstrap state when the backup holds none.
            val restoredState = backedUp?.state ?: bootstrapState
            saveWithProfile(localState, restoredState)
            val result = reportRestore(files, backedUp, restoredState)

            // A restored workspace is used as it is, without `up`, so it needs the sshConfig, env.sh,
            // tool wrappers and network mode that `up` would have written.
            clusterConfigurationService.writeSshAndEnvironmentFiles(Path.of(workingDirectory), restoredState)

            VpcRestoreResult(restoredState, result)
        }

    /**
     * Reports what a VPC restore wrote: the other files, then the saved state when the backup held
     * one. Returns the whole restore, the saved state included.
     */
    private fun reportRestore(
        files: RestoreResult,
        backedUp: BackedUpState?,
        restoredState: ClusterState,
    ): RestoreResult {
        val result =
            if (backedUp == null) {
                files
            } else {
                eventBus.emit(Event.Backup.ConfigRestored(BackupTarget.STATE_JSON.displayName, backedUp.uri))
                RestoreResult(files.successfulTargets + BackupTarget.STATE_JSON, files.filesRestored + 1)
            }
        eventBus.emit(
            if (result.hasRestores()) {
                Event.Backup.RestoreComplete(result.successfulTargets.map { it.displayName })
            } else {
                Event.Backup.RestoreEmpty
            },
        )
        if (backedUp == null) {
            log.warn { "state.json was not found in S3 backup, using bootstrap state" }
        } else {
            eventBus.emit(
                Event.Backup.StateRestored(
                    clusterName = restoredState.name,
                    clusterId = restoredState.clusterId,
                    hostCount = restoredState.hosts.values.sumOf { it.size },
                ),
            )
        }
        return result
    }

    /**
     * The backed-up `state.json`, or null when the backup holds none. It is read from a temporary
     * directory outside the workspace, which is deleted after, so nothing is written into the
     * workspace before its location is checked. A backed-up file that cannot be read fails naming its
     * place in the backup, not the deleted temporary copy.
     */
    private fun backedUpState(bootstrapState: ClusterState): BackedUpState? {
        val staging = Files.createTempDirectory(Constants.ClusterStateFile.RESTORE_STAGING_PREFIX).toFile()
        val backedUp =
            runCatchingException {
                val file = File(staging, CLUSTER_STATE)
                clusterBackupService
                    .downloadState(bootstrapState, file.toPath())
                    .getOrThrow()
                    ?.let { uri -> BackedUpState(readBackedUp(file, bootstrapState), uri) }
            }.onFailure { staging.deleteAfterFailure(it) }
                .getOrThrow()
        staging.deleteWithoutFollowingLinks()
        return backedUp
    }

    /**
     * Decodes the staged copy. A parse failure is reported by its cause, because the decoder's own
     * message names the deleted staging path; any other failure keeps its message. A state that
     * records no target (a hand-edited `"target": null`) fails here, before anything is written:
     * its location cannot be checked, and every later command would refuse the workspace. Every
     * such failure ends with the way out, because nothing in the workspace can repair the backup.
     */
    private fun readBackedUp(
        file: File,
        bootstrapState: ClusterState,
    ): ClusterState =
        runCatchingException {
            ClusterStateManager(file, stateFormat).load().also { state ->
                checkNotNull(state.target) { "it records no target, so its location cannot be checked" }
            }
        }.getOrElse { failure ->
            val backedUp = BackupTarget.STATE_JSON.pathProvider(ClusterStoragePath.from(bootstrapState))
            val reason = (failure as? SerializationException)?.cause?.message ?: failure.message
            throw IllegalStateException(
                "Cannot read the backed-up $CLUSTER_STATE at $backedUp: $reason\n$UNREADABLE_BACKUP_REMEDY",
                failure,
            )
        }

    /**
     * Writes `state.local.json` and then saves [state]. A save that fails undoes the write: a forced
     * restore gets back the profile beside the `state.json` it kept, and a new workspace keeps no
     * profile for a cluster it does not hold. A file that could not be read is deleted, because no
     * command can use it.
     */
    private fun saveWithProfile(
        localState: WorkspaceLocalStateFile,
        state: ClusterState,
    ) {
        val previous = localState.read()
        localState.write(restoringProfile.name)
        runCatchingException { clusterStateManager.replace(state) }
            .onFailure { failure -> localState.undoWrite(previous, failure) }
            .getOrThrow()
    }

    /** Puts [previous] back after [failure]; a failed undo is attached to [failure] as suppressed. */
    private fun WorkspaceLocalStateFile.undoWrite(
        previous: StoredProfileName,
        failure: Throwable,
    ) {
        when (previous) {
            is StoredProfileName.Found ->
                runCatchingException { write(previous.name) }.onFailure(failure::addSuppressed)
            StoredProfileName.Absent, is StoredProfileName.Unreadable -> displayFile.deleteAfterFailure(failure)
        }
    }

    /**
     * Fails a forced restore into a bound workspace unless the restoring profile is the one
     * [localState] names. It runs before the restore reads the VPC or writes a file.
     *
     * @throws CommandFailedException after it emits [Event.Backup.RestoreIntoBoundWorkspace], or the
     *   refusal of a missing or unreadable `state.local.json`
     */
    private fun requireRestoringProfileIsBound(localState: WorkspaceLocalStateFile) {
        val bound = eventBus.requireBoundProfile(localState)
        if (bound == restoringProfile.name) return
        val refusal =
            Event.Backup.RestoreIntoBoundWorkspace(
                workspaceProfile = bound,
                activeProfile = restoringProfile.name,
                activeSource = restoringProfile.active.source,
            )
        eventBus.emit(refusal)
        throw CommandFailedException(refusal.toDisplayString())
    }

    /**
     * Fails the restore when the backed-up cluster is at another location than the active profile's:
     * every later command would refuse the workspace. [workspaceBound] (the workspace holds a
     * `state.json`) picks the remedy: a bound workspace keeps its profile.
     *
     * @throws CommandFailedException after it emits [Event.Backup.RestoreLocationMismatch]
     */
    private fun requireActiveLocation(
        recorded: Target,
        workspaceBound: Boolean,
    ) {
        val active = restoringProfile.location()
        if (recorded.location == active) return
        val mismatch =
            Event.Backup.RestoreLocationMismatch(
                backupLocation = recorded.location.displayName,
                activeProfile = restoringProfile.name,
                activeSource = restoringProfile.active.source,
                activeLocation = active.displayName,
                workspaceBound = workspaceBound,
            )
        eventBus.emit(mismatch)
        throw CommandFailedException(mismatch.toDisplayString())
    }

    override fun backupAll(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<BackupResult> = clusterBackupService.backupAll(workingDirectory, clusterState)

    override fun backupChanged(
        workingDirectory: String,
        clusterState: ClusterState,
    ): Result<IncrementalBackupResult> = clusterBackupService.backupChanged(workingDirectory, clusterState)

    companion object {
        private val log = KotlinLogging.logger {}

        /** The way out of a backup whose state cannot be read: nothing in the workspace can repair it. */
        private const val UNREADABLE_BACKUP_REMEDY =
            "The workspace was left as it was. The backup cannot be repaired from here; run 'init' in a new workspace."
    }
}
