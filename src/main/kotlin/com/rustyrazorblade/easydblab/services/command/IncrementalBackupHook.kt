package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.TriggerBackup
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.services.ClusterBackupService
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.File

/**
 * Backs up the workspace's changed configuration files to S3 after a [TriggerBackup] command
 * succeeds. It hashes every backup target and uploads only the files whose hash changed since the
 * last backup, then merges the new hashes into `state.json`.
 *
 * A failed upload is reported as [Event.Backup.IncrementalBackupFailed] and does not fail the
 * command. A `state.json` that cannot be read fails it.
 *
 * @param backupService built on first use, so the S3 chain stays off the startup path (profile
 *   setup runs with no `profile.yaml`)
 * @param workspace the workspace whose files are backed up
 */
class IncrementalBackupHook(
    private val clusterStateManager: ClusterStateManager,
    private val backupService: Lazy<ClusterBackupService>,
    private val workspace: File,
    private val eventBus: EventBus,
) : PostSuccessHook {
    override fun applies(annotations: List<Annotation>): Boolean = annotations.any { it is TriggerBackup }

    override fun run(command: PicoCommand) {
        // Skip if no state file exists
        if (!clusterStateManager.exists()) {
            log.debug { "Skipping backup: no state file exists" }
            return
        }

        val state = clusterStateManager.load()

        // Skip if no S3 bucket configured
        if (state.s3Bucket.isNullOrBlank()) {
            log.debug { "Skipping backup: no S3 bucket configured" }
            return
        }

        backupService.value
            .backupChanged(workspace.absolutePath, state)
            .onSuccess { result ->
                if (result.filesUploaded > 0) {
                    // Update state with new hashes
                    clusterStateManager.update { it.backupHashes = it.backupHashes + result.updatedHashes }
                    eventBus.emit(Event.Backup.IncrementalBackupComplete(result.filesUploaded))
                }
            }.onFailure { e ->
                log.warn(e) { "Incremental backup failed" }
                eventBus.emit(Event.Backup.IncrementalBackupFailed(e.message ?: "Unknown error"))
            }
    }

    companion object {
        private val log = KotlinLogging.logger {}
    }
}
