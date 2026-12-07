package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.commands.spark.SparkSubmit
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.SparkClusterInfo
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigModule
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.InMemoryObjectStore
import com.rustyrazorblade.easydblab.services.ObjectStore
import com.rustyrazorblade.easydblab.services.ObjectStoreFiles
import com.rustyrazorblade.easydblab.services.SparkService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File

class SparkSubmitTest : BaseKoinTest() {
    private lateinit var mockSparkService: SparkService
    private val objectStore = InMemoryObjectStore()
    private val writes = mutableListOf<ClusterStoragePath>()

    /** The in-memory store, recording every file the command writes, in any bucket. */
    private val recordingStore =
        object : ObjectStore by objectStore {
            override fun put(
                localFile: File,
                remotePath: ClusterStoragePath,
            ) {
                writes += remotePath
                objectStore.put(localFile, remotePath)
            }
        }
    private lateinit var mockClusterStateManager: ClusterStateManager

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                // Mock SparkService
                single {
                    mock<SparkService>().also {
                        mockSparkService = it
                    }
                }

                // The real file operations over an in-memory store
                single { ObjectStoreFiles(recordingStore, get<EventBus>()) }

                // Mock ClusterStateManager
                single {
                    mock<ClusterStateManager>().also {
                        mockClusterStateManager = it
                    }
                }
            },
        )

    @Test
    fun `local JAR upload should use cluster-specific S3 path`(
        @TempDir tempDir: File,
    ) {
        // Set up ClusterState
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        val testBucket = "easy-db-lab-test-12345678"
        val state =
            ClusterState(
                name = "test-cluster",
                s3Bucket = testBucket,
                clusterId = "test-id",
            )
        manager.replace(state)

        // The storage path the upload would use
        val clusterPath = state.storagePath()
        val jarPath = clusterPath.spark().resolve("test-app.jar")

        // Verify the path follows the account bucket format with cluster prefix
        assertThat(jarPath.toString()).isEqualTo("$testBucket/clusters/test-cluster-test-id/spark/test-app.jar")

        // Verify the key (for S3 SDK) follows the correct format
        assertThat(jarPath.getKey()).isEqualTo("clusters/test-cluster-test-id/spark/test-app.jar")

        // Verify bucket is correct
        assertThat(jarPath.bucket).isEqualTo(testBucket)
    }

    // Helper to initialize mocks by triggering Koin injection
    private fun initMocks() {
        get<SparkService>()
        get<ClusterStateManager>()
    }

    private fun storeJar(uri: String) =
        objectStore.put("jar".toByteArray(), checkNotNull(objectStore.parseUri(uri)), "application/java-archive")

    // ========== EXECUTE TESTS ==========

    @Test
    fun `execute with S3 JAR path should not upload`(
        @TempDir tempDir: File,
    ) {
        // Given - set up cluster state
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())
        val state = ClusterState(name = "test-cluster")
        manager.replace(state)

        val testClusterId = "j-TEST123"
        val validClusterInfo =
            SparkClusterInfo(
                clusterId = testClusterId,
                name = "test-cluster",
                masterPublicDns = "master.example.com",
                state = "WAITING",
            )

        // Initialize mocks before use
        initMocks()

        val command = SparkSubmit()
        command.jarPath = "mem://test-bucket/jars/app.jar"
        command.mainClass = "com.example.Main"

        // Set up mocks
        whenever(mockSparkService.validateCluster()).thenReturn(Result.success(validClusterInfo))
        storeJar("mem://test-bucket/jars/app.jar")
        whenever(mockSparkService.submitJob(any()))
            .thenReturn(Result.success("s-STEPID"))

        // When
        command.execute()

        // Then - should not upload since it's already an S3 path
        assertThat(writes).isEmpty()
        verify(mockSparkService).submitJob(
            argThat { req ->
                req.clusterId == testClusterId &&
                    req.jarPath == "mem://test-bucket/jars/app.jar" &&
                    req.mainClass == "com.example.Main"
            },
        )
    }

    @Test
    fun `a stored jar URI is submitted in the form of the object that was checked`() {
        initMocks()
        whenever(mockSparkService.validateCluster())
            .thenReturn(Result.success(SparkClusterInfo("j-TEST123", "test-cluster", "master.example.com", "WAITING")))
        whenever(mockSparkService.submitJob(any())).thenReturn(Result.success("s-STEPID"))
        storeJar("mem://test-bucket/jars/app.jar")
        val command = SparkSubmit()
        command.jarPath = "mem://test-bucket//jars/app.jar/"
        command.mainClass = "com.example.Main"

        command.execute()

        verify(mockSparkService).submitJob(argThat { req -> req.jarPath == "mem://test-bucket/jars/app.jar" })
    }

    @Test
    fun `execute should fail fast when S3 JAR does not exist`() {
        val validClusterInfo =
            SparkClusterInfo(
                clusterId = "j-TEST123",
                name = "test-cluster",
                masterPublicDns = "master.example.com",
                state = "WAITING",
            )

        initMocks()

        val command = SparkSubmit()
        command.jarPath = "mem://test-bucket/jars/nonexistent.jar"
        command.mainClass = "com.example.Main"

        whenever(mockSparkService.validateCluster()).thenReturn(Result.success(validClusterInfo))

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("does not exist in the object store")
            .hasMessageContaining("mem://test-bucket/jars/nonexistent.jar")

        // Should never attempt to submit the job
        verify(mockSparkService, never()).submitJob(any())
    }

    @Test
    fun `execute with local JAR should upload to S3`(
        @TempDir tempDir: File,
    ) {
        // Given - set up cluster state and local JAR
        val state =
            ClusterState(name = "test-cluster", s3Bucket = "easy-db-lab-test-12345678", dataBucket = "easy-db-lab-data-test")

        val localJar = File(tempDir, "app.jar")
        localJar.writeText("test jar content")

        val testClusterId = "j-TEST123"
        val validClusterInfo =
            SparkClusterInfo(
                clusterId = testClusterId,
                name = "test-cluster",
                masterPublicDns = "master.example.com",
                state = "WAITING",
            )

        // Initialize mocks before use
        initMocks()

        val command = SparkSubmit()
        command.jarPath = localJar.absolutePath
        command.mainClass = "com.example.Main"

        // Set up mocks - need to capture the S3 path from upload
        val expectedS3Path = ClusterStoragePath.root(state.dataBucket).resolve("spark").resolve("app.jar")

        whenever(mockClusterStateManager.load()).thenReturn(state)
        whenever(mockSparkService.validateCluster()).thenReturn(Result.success(validClusterInfo))
        whenever(mockSparkService.submitJob(any()))
            .thenReturn(Result.success("s-STEPID"))

        // When
        command.execute()

        // Then - should upload since it's a local path
        assertThat(objectStore.get(expectedS3Path)).isEqualTo(localJar.readBytes())
        verify(mockSparkService).submitJob(
            argThat { req ->
                req.clusterId == testClusterId &&
                    req.jarPath == objectStore.uriOf(expectedS3Path) &&
                    req.mainClass == "com.example.Main"
            },
        )
    }

    @Test
    fun `execute should fail when cluster validation fails`() {
        // Initialize mocks before use
        initMocks()

        val command = SparkSubmit()
        command.jarPath = "mem://test-bucket/jars/app.jar"
        command.mainClass = "com.example.Main"

        whenever(mockSparkService.validateCluster())
            .thenReturn(Result.failure(IllegalStateException("No EMR cluster found")))

        // When/Then
        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No EMR cluster found")
    }

    @Test
    fun `execute should fail when job submission fails`() {
        val validClusterInfo =
            SparkClusterInfo(
                clusterId = "j-TEST123",
                name = "test-cluster",
                masterPublicDns = "master.example.com",
                state = "WAITING",
            )

        // Initialize mocks before use
        initMocks()

        val command = SparkSubmit()
        command.jarPath = "mem://test-bucket/jars/app.jar"
        command.mainClass = "com.example.Main"

        whenever(mockSparkService.validateCluster()).thenReturn(Result.success(validClusterInfo))
        storeJar("mem://test-bucket/jars/app.jar")
        whenever(mockSparkService.submitJob(any()))
            .thenReturn(Result.failure(RuntimeException("EMR API error")))

        // When/Then
        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("EMR API error")
    }

    @Test
    fun `execute should fail when local JAR file does not exist`() {
        val validClusterInfo =
            SparkClusterInfo(
                clusterId = "j-TEST123",
                name = "test-cluster",
                masterPublicDns = "master.example.com",
                state = "WAITING",
            )

        // Initialize mocks before use
        initMocks()

        val command = SparkSubmit()
        command.jarPath = "/nonexistent/path/app.jar"
        command.mainClass = "com.example.Main"

        whenever(mockSparkService.validateCluster()).thenReturn(Result.success(validClusterInfo))

        // When/Then
        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("does not exist")
    }

    @Test
    fun `a jar URI of a scheme the store does not read is refused by name, not read as a local file`() {
        initMocks()
        whenever(mockSparkService.validateCluster())
            .thenReturn(Result.success(SparkClusterInfo("j-TEST123", "test-cluster", "master.example.com", "WAITING")))
        val command = SparkSubmit()
        command.jarPath = "gs://bucket/jars/app.jar"
        command.mainClass = "com.example.Main"

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("gs://")
            .hasMessageContaining("not in the object store's URI form")
        assertThat(writes).isEmpty()
        verify(mockSparkService, never()).submitJob(any())
    }

    @Test
    fun `a jar URI that names only a bucket is refused before any store call`() {
        initMocks()
        whenever(mockSparkService.validateCluster())
            .thenReturn(Result.success(SparkClusterInfo("j-TEST123", "test-cluster", "master.example.com", "WAITING")))
        val command = SparkSubmit()
        command.jarPath = "mem://bucket"
        command.mainClass = "com.example.Main"

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("names a bucket")
        verify(mockSparkService, never()).submitJob(any())
    }

    @Test
    fun `execute should fail when local file is not a JAR`(
        @TempDir tempDir: File,
    ) {
        val notAJar = File(tempDir, "app.txt")
        notAJar.writeText("not a jar")

        val validClusterInfo =
            SparkClusterInfo(
                clusterId = "j-TEST123",
                name = "test-cluster",
                masterPublicDns = "master.example.com",
                state = "WAITING",
            )

        // Initialize mocks before use
        initMocks()

        val command = SparkSubmit()
        command.jarPath = notAJar.absolutePath
        command.mainClass = "com.example.Main"

        whenever(mockSparkService.validateCluster()).thenReturn(Result.success(validClusterInfo))

        // When/Then
        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining(".jar extension")
    }
}
