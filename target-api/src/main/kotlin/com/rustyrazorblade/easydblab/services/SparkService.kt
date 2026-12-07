package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.SparkClusterInfo
import com.rustyrazorblade.easydblab.events.Event
import java.nio.file.Path
import java.time.Instant

/**
 * Configuration for submitting a Spark job.
 *
 * @property clusterId The Spark cluster ID
 * @property jarPath The JAR file's URI in the object store
 * @property mainClass Main class to execute
 * @property jobArgs Arguments to pass to the Spark application
 * @property jobName Optional job name (defaults to main class)
 * @property sparkConf Spark configuration properties (passed as --conf key=value)
 * @property envVars Environment variables (passed to both executor and app master)
 */
data class SparkJobRequest(
    val clusterId: String,
    val jarPath: String,
    val mainClass: String,
    val jobArgs: List<String> = listOf(),
    val jobName: String? = null,
    val sparkConf: Map<String, String> = emptyMap(),
    val envVars: Map<String, String> = emptyMap(),
)

/**
 * Service for managing the Spark job lifecycle on a Spark cluster.
 *
 * This service encapsulates all Spark operations including job submission,
 * monitoring, and status checking. It provides a centralized interface for
 * Spark operations that can be used by multiple commands.
 *
 * All operations return Result types for explicit error handling following
 * the established pattern in this codebase.
 *
 * Future implementations could support alternative Spark providers such as:
 * - LocalSparkService for local development
 * - DatabricksSparkService for cloud-agnostic deployments
 */
interface SparkService {
    /**
     * Submits a Spark job to the Spark cluster.
     *
     * @param request The spark job submission configuration
     * @return Result containing the step ID on success, or error on failure
     */
    fun submitJob(request: SparkJobRequest): Result<String>

    /**
     * Waits for a Spark job to complete, polling the cluster for status updates.
     *
     * This method blocks until the job reaches a terminal state (COMPLETED, FAILED, or CANCELLED).
     * It polls the cluster periodically and provides progress updates via OutputHandler.
     *
     * @param clusterId The Spark cluster ID
     * @param stepId The step ID to monitor
     * @return Result containing the final JobStatus on success, or error on failure
     */
    fun waitForJobCompletion(
        clusterId: String,
        stepId: String,
    ): Result<JobStatus>

    /**
     * Gets the current status of a Spark job.
     *
     * This is a non-blocking call that returns the current job state.
     *
     * @param clusterId The Spark cluster ID
     * @param stepId The step ID
     * @return Result containing the current JobStatus, or error on failure
     */
    fun getJobStatus(
        clusterId: String,
        stepId: String,
    ): Result<JobStatus>

    /**
     * Validates that the Spark cluster exists and is in a valid state for job submission.
     *
     * Valid states are: WAITING, RUNNING
     *
     * @return Result containing SparkClusterInfo if cluster is valid, or error if not found or in invalid state
     */
    fun validateCluster(): Result<SparkClusterInfo>

    /**
     * Lists recent Spark jobs on the Spark cluster.
     *
     * @param clusterId The Spark cluster ID
     * @param limit Maximum number of jobs to return (default 10)
     * @return Result containing a list of JobInfo objects, or error on failure
     */
    fun listJobs(
        clusterId: String,
        limit: Int = DEFAULT_JOB_LIST_LIMIT,
    ): Result<List<JobInfo>>

    /**
     * Retrieves the log content for a Spark job step.
     *
     * Downloads the step's log from the object store, decompresses it, and returns the content.
     *
     * @param clusterId The Spark cluster ID
     * @param stepId The step ID
     * @param logType The type of log to retrieve (default: STDOUT)
     * @return Result containing the log content as a String, or error on failure
     */
    fun getStepLogs(
        clusterId: String,
        stepId: String,
        logType: LogType = LogType.STDOUT,
    ): Result<String>

    /**
     * Fetches a step's stderr from the object store, if the cluster has uploaded it.
     *
     * When the log is in the object store, downloads it the way [getStepLogs] does and returns its text.
     * When it is not, returns the object store path where the cluster will upload it.
     *
     * @param clusterId The Spark cluster ID
     * @param stepId The step ID
     * @return Result containing the log text or its future object store path, or error on failure
     */
    fun fetchStepStderr(
        clusterId: String,
        stepId: String,
    ): Result<StepStderr>

    /**
     * Downloads all of the Spark cluster's logs into a local directory named for the step ID.
     *
     * Downloads the complete log directory structure from the object store into the workspace logs directory,
     * preserving the relative path structure. This includes node logs, container logs,
     * and the cluster's infrastructure logs.
     *
     * @param stepId The step ID to use for the local directory name
     * @return Result containing the local path where logs were saved, or error on failure
     */
    fun downloadAllLogs(stepId: String): Result<Path>

    /**
     * Downloads only the step-specific logs (stdout and stderr) for a Spark job.
     *
     * This is faster than downloadAllLogs() and downloads only the most relevant
     * logs for debugging Spark job failures:
     * - stdout.gz: Spark application output
     * - stderr.gz: Error messages and stack traces
     *
     * Logs are saved to logs/{clusterId}/{stepId}/ and decompressed.
     *
     * @param clusterId The Spark cluster ID
     * @param stepId The step ID
     * @return Result containing the local path where logs were saved, or error on failure
     */
    fun downloadStepLogs(
        clusterId: String,
        stepId: String,
    ): Result<Path>

    /**
     * Gets detailed information about a step: its state, timeline, configuration and failure.
     *
     * This returns comprehensive step information including timing, configuration,
     * and failure details which is useful for debugging failed jobs.
     *
     * @param clusterId The Spark cluster ID
     * @param stepId The step ID
     * @return Result containing the detailed step information, or error on failure
     */
    fun getStepDetails(
        clusterId: String,
        stepId: String,
    ): Result<StepDetails>

    /**
     * Represents the status of a Spark job.
     *
     * @property state The current job state
     * @property stateChangeReason Optional reason for state change (e.g., "User request")
     * @property failureDetails Optional details if the job failed
     */
    data class JobStatus(
        val state: SparkJobState,
        val stateChangeReason: String? = null,
        val failureDetails: String? = null,
    )

    /**
     * Information about a Spark job.
     *
     * @property stepId The step ID
     * @property name The job name
     * @property state The current job state
     * @property startTime When the job started (null if not yet started)
     */
    data class JobInfo(
        val stepId: String,
        val name: String,
        val state: SparkJobState,
        val startTime: Instant?,
    )

    /**
     * Detailed step information for debugging.
     *
     * @property stepId The step ID
     * @property name The step name
     * @property state The current job state
     * @property stateChangeReasonCode Code indicating why state changed (e.g., "PENDING")
     * @property stateChangeReasonMessage Detailed reason for state change
     * @property failureReason Reason for failure if applicable
     * @property failureMessage Detailed failure message
     * @property failureLogFile Object store path to the failure log file
     * @property creationTime When the step was created
     * @property startTime When the step started running
     * @property endTime When the step completed
     * @property jarPath The JAR file being executed
     * @property mainClass The main class being executed
     * @property args The arguments passed to the step
     */
    data class StepDetails(
        val stepId: String,
        val name: String,
        val state: SparkJobState,
        val stateChangeReasonCode: String?,
        val stateChangeReasonMessage: String?,
        val failureReason: String?,
        val failureMessage: String?,
        val failureLogFile: String?,
        val creationTime: Instant?,
        val startTime: Instant?,
        val endTime: Instant?,
        val jarPath: String?,
        val mainClass: String?,
        val args: List<String>,
    ) {
        /**
         * Convert to a structured [Event.Emr.SparkStepDetails] event.
         */
        fun toEvent(): Event.Emr.SparkStepDetails {
            val durationSecs =
                if (startTime != null && endTime != null) {
                    java.time.Duration
                        .between(startTime, endTime)
                        .seconds
                } else {
                    null
                }
            return Event.Emr.SparkStepDetails(
                stepId = stepId,
                name = name,
                state = state.name,
                stateChangeReasonCode = stateChangeReasonCode,
                stateChangeReasonMessage = stateChangeReasonMessage,
                creationTime = creationTime?.toString(),
                startTime = startTime?.toString(),
                endTime = endTime?.toString(),
                durationSeconds = durationSecs,
                jarPath = jarPath,
                mainClass = mainClass,
                args = args,
                failureReason = failureReason,
                failureMessage = failureMessage,
                failureLogFile = failureLogFile,
            )
        }
    }

    /**
     * A step's stderr as [fetchStepStderr] found it: downloaded, or not in the object store yet.
     */
    sealed interface StepStderr {
        /** The cluster has uploaded the log; [content] is its decompressed text. */
        data class Available(
            val content: String,
        ) : StepStderr

        /** The cluster has not uploaded the log yet; it will appear at [uri]. */
        data class NotUploaded(
            val uri: String,
        ) : StepStderr
    }

    /**
     * Types of step logs available in the object store.
     */
    enum class LogType(
        val filename: String,
    ) {
        STDOUT("stdout.gz"),
        STDERR("stderr.gz"),
        CONTROLLER("controller.gz"),
    }

    /**
     * Cancels a running or pending Spark job step on the Spark cluster.
     *
     * Cancellation is asynchronous — the step may not be cancelled immediately.
     *
     * @param clusterId The Spark cluster ID
     * @param stepId The step ID to cancel
     * @return Result containing the CancelJobResult with status and reason
     */
    fun cancelJob(
        clusterId: String,
        stepId: String,
    ): Result<CancelJobResult>

    /**
     * Result of a job cancellation request.
     *
     * @property stepId The step ID that was targeted
     * @property status The cancel status (e.g., SUBMITTED, FAILED)
     * @property reason Optional reason if cancellation failed
     */
    data class CancelJobResult(
        val stepId: String,
        val status: String,
        val reason: String? = null,
    )

    companion object {
        const val DEFAULT_JOB_LIST_LIMIT = 10
    }
}
