package com.rustyrazorblade.easydblab.commands.spark

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.services.ObjectStoreFiles
import com.rustyrazorblade.easydblab.services.SparkJobRequest
import com.rustyrazorblade.easydblab.services.SparkService
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import java.io.File

/**
 * Submit a Spark job to the provisioned EMR cluster.
 *
 * This command submits JAR-based Spark applications to the EMR cluster that was created during
 * environment initialization. It supports both S3 JAR paths and local JAR files (which are
 * automatically uploaded to S3).
 */
@RequireProfileSetup
@Command(
    name = "submit",
    description = ["Submit Spark job to EMR cluster"],
)
class SparkSubmit : PicoBaseCommand() {
    private val sparkService: SparkService by inject()
    private val files: ObjectStoreFiles by inject()

    @Option(
        names = ["--jar"],
        description = ["Path to JAR file: a local path, or the URI of a jar in the object store"],
        required = true,
    )
    lateinit var jarPath: String

    @Option(
        names = ["--main-class"],
        description = ["Main class to execute"],
        required = true,
    )
    lateinit var mainClass: String

    @Option(
        names = ["--args"],
        description = ["Arguments to pass to the Spark application"],
        arity = "0..*",
    )
    var jobArgs: List<String> = listOf()

    @Option(
        names = ["--wait"],
        description = ["Wait for job completion"],
    )
    var wait: Boolean = false

    @Option(
        names = ["--name"],
        description = ["Job name (defaults to main class)"],
    )
    var jobName: String? = null

    @Option(
        names = ["--conf"],
        description = ["Spark configuration (key=value), can be repeated"],
        arity = "0..*",
    )
    var sparkConf: List<String> = listOf()

    @Option(
        names = ["--env"],
        description = ["Environment variable (KEY=value), can be repeated"],
        arity = "0..*",
    )
    var envVars: List<String> = listOf()

    override fun execute() {
        // Validate cluster exists and is in valid state
        val clusterInfo =
            sparkService
                .validateCluster()
                .getOrElse { error ->
                    error(error.message ?: "Failed to validate EMR cluster")
                }

        // Determine JAR location: a URI in the object store, or a local file to upload
        val jarUri =
            files.parseUri(jarPath)?.let { stored ->
                require(stored.getKey().isNotEmpty()) { "--jar names a bucket, not a JAR in it: $jarPath" }
                // Validate the stored jar exists before submitting
                require(files.fileExists(stored)) {
                    "JAR file does not exist in the object store: $jarPath"
                }
                // Submit the object that was checked, in the store's own form of its URI
                files.uriOf(stored).also { println("Using stored JAR: $it") }
            } ?: uploadLocalJar(jarPath)

        // Parse --conf options into map
        val sparkConfMap =
            sparkConf.associate { conf ->
                val parts = conf.split("=", limit = 2)
                require(parts.size == 2) { "Invalid --conf format: $conf (expected key=value)" }
                parts[0] to parts[1]
            }

        // Parse --env options into map
        val envVarsMap =
            envVars.associate { env ->
                val parts = env.split("=", limit = 2)
                require(parts.size == 2) { "Invalid --env format: $env (expected KEY=value)" }
                parts[0] to parts[1]
            }

        // Submit job to EMR
        val stepId =
            sparkService
                .submitJob(
                    SparkJobRequest(
                        clusterId = clusterInfo.clusterId,
                        jarPath = jarUri,
                        mainClass = mainClass,
                        jobArgs = jobArgs,
                        jobName = jobName,
                        sparkConf = sparkConfMap,
                        envVars = envVarsMap,
                    ),
                ).getOrElse { exception ->
                    error(exception.message ?: "Failed to submit Spark job")
                }

        eventBus.emit(Event.Emr.JobSubmitted(stepId, clusterInfo.clusterId))

        // Optionally wait for completion
        if (wait) {
            sparkService
                .waitForJobCompletion(clusterInfo.clusterId, stepId)
                .getOrElse { exception ->
                    error(exception.message ?: "Job failed")
                }
        } else {
            eventBus.emit(Event.Emr.JobSubmittedCheckStatus(stepId))
        }
    }

    private fun uploadLocalJar(localPath: String): String {
        val scheme =
            Constants.ObjectStorage.URI_SCHEME
                .find(localPath)
                ?.groupValues
                ?.get(1)
        require(scheme == null) {
            "--jar names a $scheme:// URI that is not in the object store's URI form (the scheme must match exactly): $localPath"
        }
        val localFile = File(localPath)
        require(localFile.exists()) { "JAR file does not exist: $localPath" }
        require(localPath.endsWith(".jar")) { "File must have .jar extension: $localPath" }

        // Upload to the per-cluster data bucket under spark/
        val clusterState = clusterStateManager.load()
        val uploadPath = ClusterStoragePath.root(clusterState.dataBucket).resolve("spark").resolve(localFile.name)

        // The adapter retries the upload; ObjectStoreFiles reports its progress
        files.uploadFile(localFile, uploadPath, showProgress = true)

        return files.uriOf(uploadPath)
    }
}
