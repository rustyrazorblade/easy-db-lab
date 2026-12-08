package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigModule
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.ObjectStoreFiles
import com.rustyrazorblade.easydblab.services.SparkService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.mock
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPOutputStream

/**
 * Step logs fetched through the real [S3ObjectStore] against LocalStack S3.
 *
 * `spark status --logs` saves a step's stderr under the local logs directory. EMR re-uploads that
 * stderr while the step runs and once more after it ends, so a later fetch must show the object
 * S3 holds now, not the copy an earlier fetch saved.
 */
class EMRSparkServiceStepLogsIntegrationTest {
    private val bucket = "emr-step-logs-test-bucket"
    private val clusterId = "j-STEPLOGS"
    private val stepId = "s-STEPLOGS"

    @Test
    fun `a later fetch of a step's stderr shows the copy S3 holds now, not the one saved earlier`(
        @TempDir tempDir: Path,
    ) {
        val s3Client = LocalStackClients.s3Client()
        SharedLocalStack.createBucket(bucket)
        val clusterState = ClusterState(name = "test-cluster", clusterId = "c-steplogs", s3Bucket = bucket)
        val clusterStateManager =
            ClusterStateManager(File(tempDir.toFile(), "state.json"), FlatInitConfigModule()).also {
                it.replace(clusterState)
            }
        val eventBus = EventBus()
        val objectStore = S3ObjectStore(s3Client)
        val logsDir = tempDir.resolve("logs")
        val sparkService =
            EMRSparkService(
                mock(),
                ObjectStoreFiles(objectStore, eventBus),
                clusterStateManager,
                mock(),
                eventBus,
                logsDir = logsDir,
            )
        val stderrPath =
            EmrLogPaths.stepLog(ClusterStoragePath.from(clusterState), clusterId, stepId, SparkService.LogType.STDERR.filename)

        objectStore.put(gzipped(tempDir, "partial", "INFO starting driver\n"), stderrPath)
        val early = sparkService.fetchStepStderr(clusterId, stepId).getOrThrow()
        val finalStderr = "INFO starting driver\nException in thread \"main\" java.lang.IllegalStateException: keyspace missing\n"
        objectStore.put(gzipped(tempDir, "final", finalStderr), stderrPath)

        val later = sparkService.fetchStepStderr(clusterId, stepId).getOrThrow()

        assertThat(early).isEqualTo(SparkService.StepStderr.Available("INFO starting driver\n"))
        assertThat(later).isEqualTo(SparkService.StepStderr.Available(finalStderr))
        assertThat(logsDir.resolve(clusterId).resolve(stepId).resolve("stderr")).hasContent(finalStderr)
    }

    private fun gzipped(
        dir: Path,
        name: String,
        content: String,
    ): File {
        val file = dir.resolve("$name.gz")
        GZIPOutputStream(Files.newOutputStream(file)).use { it.write(content.toByteArray()) }
        return file.toFile()
    }
}
