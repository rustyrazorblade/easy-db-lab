package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.annotations.TriggerBackup
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.ClusterBackupService
import com.rustyrazorblade.easydblab.services.IncrementalBackupResult
import kotlinx.serialization.SerializationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.koin.test.get
import org.mockito.kotlin.mock
import java.io.File

/**
 * [IncrementalBackupHook] uploads the changed workspace files after a [TriggerBackup] command and
 * merges the new hashes into `state.json`. The real state manager runs over the test workspace; the
 * backup service is a fake, because Mockito cannot stub a Kotlin `Result`.
 */
class IncrementalBackupHookTest : BaseKoinTest() {
    @TriggerBackup
    private class BackupMarked

    /** A backup service that records each call's workspace path and answers with [answer]. */
    private class RecordingBackup(
        private val answer: Result<IncrementalBackupResult>,
    ) : ClusterBackupService by mock<ClusterBackupService>() {
        val paths = mutableListOf<String>()

        override fun backupChanged(
            workingDirectory: String,
            clusterState: ClusterState,
        ): Result<IncrementalBackupResult> {
            paths += workingDirectory
            return answer
        }
    }

    private val eventBus = EventBus()
    private val events = recordEvents(eventBus)
    private val stateManager: ClusterStateManager get() = get()

    private fun uploaded(count: Int) =
        Result.success(
            IncrementalBackupResult(
                filesChecked = 3,
                filesUploaded = count,
                filesSkipped = 3 - count,
                updatedHashes =
                    mapOf(
                        "b" to "2",
                    ),
            ),
        )

    private fun run(backup: ClusterBackupService) =
        IncrementalBackupHook(stateManager, lazy { backup }, context.workingDirectory, eventBus).run(NoopCommand())

    private fun stateWithBucket(bucket: String?) =
        stateManager.replace(
            ClusterState(
                name = "lab",
                s3Bucket = bucket,
                backupHashes =
                    mapOf(
                        "a" to "1",
                    ),
            ),
        )

    @Test
    fun `no state file backs up nothing`() {
        val backup = RecordingBackup(uploaded(2))

        run(backup)

        assertThat(backup.paths).isEmpty()
    }

    @Test
    fun `a blank bucket backs up nothing`() {
        stateWithBucket(" ")
        val backup = RecordingBackup(uploaded(2))

        run(backup)

        assertThat(backup.paths).isEmpty()
    }

    /** Controls: assign the new hashes instead of merging (hash `a` is lost); pass another path (the path fails). */
    @Test
    fun `uploaded files merge their hashes into the state and report the count`() {
        stateWithBucket("bucket")
        val backup = RecordingBackup(uploaded(2))

        run(backup)

        assertThat(backup.paths).containsExactly(context.workingDirectory.absolutePath)
        assertThat(stateManager.load().backupHashes).isEqualTo(mapOf("a" to "1", "b" to "2"))
        assertThat(events).containsExactly(Event.Backup.IncrementalBackupComplete(2))
    }

    /** Control: emit the event on 0 uploads; the list is then not empty. */
    @Test
    fun `no uploaded file leaves the state untouched and reports nothing`() {
        stateWithBucket("bucket")

        run(RecordingBackup(uploaded(0)))

        assertThat(stateManager.load().backupHashes).isEqualTo(mapOf("a" to "1"))
        assertThat(events).isEmpty()
    }

    @Test
    fun `a failed backup reports its message and does not fail the command`() {
        stateWithBucket("bucket")

        run(RecordingBackup(Result.failure(IllegalStateException("upload refused"))))

        assertThat(events).containsExactly(Event.Backup.IncrementalBackupFailed("upload refused"))
    }

    @Test
    fun `a failure with no message reports Unknown error`() {
        stateWithBucket("bucket")

        run(RecordingBackup(Result.failure(IllegalStateException())))

        assertThat(events).containsExactly(Event.Backup.IncrementalBackupFailed("Unknown error"))
    }

    @Test
    fun `a state file that cannot be read fails the command`() {
        File(context.workingDirectory, "state.json").writeText("{")

        val backup = RecordingBackup(uploaded(2))

        assertThatThrownBy { run(backup) }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("Cannot parse the cluster state")
        assertThat(backup.paths).isEmpty()
    }

    @Test
    fun `applies only to a TriggerBackup command`() {
        val hook = IncrementalBackupHook(stateManager, lazy { error("unused") }, context.workingDirectory, eventBus)

        assertThat(hook.applies(emptyList())).isFalse()
        assertThat(hook.applies(BackupMarked::class.annotations)).isTrue()
    }
}
