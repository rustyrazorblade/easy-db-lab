package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Tests for ClusterBackupService.
 *
 * This service handles backing up cluster configuration files (kubeconfig, k8s manifests,
 * cassandra.patch.yaml) to S3, and restoring them when reconstructing state from an existing VPC.
 * It runs over a real [ObjectStoreFiles] and the in-memory store, so each test asserts on what
 * landed in the store or on disk.
 */
internal class ClusterBackupServiceTest {
    private val store = InMemoryObjectStore()
    private val writes = mutableListOf<String>()
    private val reads = mutableListOf<String>()
    private lateinit var eventBus: EventBus
    private val capturedEvents = mutableListOf<EventEnvelope>()

    @TempDir
    lateinit var tempDir: File

    private lateinit var service: ClusterBackupService

    /** The in-memory store, recording the key of every object written or read. */
    private val recordingStore =
        object : ObjectStore by store {
            override fun put(
                localFile: File,
                remotePath: ClusterStoragePath,
            ) {
                writes += remotePath.getKey()
                store.put(localFile, remotePath)
            }

            override fun get(
                remotePath: ClusterStoragePath,
                localPath: Path,
            ) {
                reads += remotePath.getKey()
                store.get(remotePath, localPath)
            }
        }

    @BeforeEach
    fun setUp() {
        capturedEvents.clear()
        eventBus = EventBus()
        eventBus.addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    capturedEvents.add(envelope)
                }

                override fun close() = Unit
            },
        )
        service = DefaultClusterBackupService(ObjectStoreFiles(recordingStore, eventBus), eventBus)
    }

    private fun stored(path: ClusterStoragePath): String = store.get(path).toString(Charsets.UTF_8)

    private fun storeText(
        path: ClusterStoragePath,
        content: String,
    ) = store.put(content.toByteArray(), path, "text/plain")

    @Nested
    inner class BackupKubeconfig {
        @Test
        fun `should upload kubeconfig file when it exists`() {
            val localKubeconfig =
                File(tempDir, "kubeconfig").apply {
                    writeText("apiVersion: v1\nclusters: []")
                }
            val clusterState = createClusterState()
            val expectedS3Path = ClusterStoragePath.from(clusterState).kubeconfig()

            val result = service.backupKubeconfig(localKubeconfig.toPath(), clusterState)

            assertThat(result.isSuccess).isTrue()
            assertThat(writes).containsExactly(expectedS3Path.getKey())
            assertThat(stored(expectedS3Path)).isEqualTo("apiVersion: v1\nclusters: []")
            assertThat(capturedEvents).anyMatch { it.event is Event.Backup.KubeconfigBackedUp }
        }

        @Test
        fun `should return failure when file does not exist`() {
            val nonExistentPath = tempDir.toPath().resolve("does-not-exist")

            val result = service.backupKubeconfig(nonExistentPath, createClusterState())

            assertThat(result.isFailure).isTrue()
            assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
            assertThat(result.exceptionOrNull()?.message).contains("does not exist")
            assertThat(writes).isEmpty()
        }

        @Test
        fun `should return failure when s3Bucket is not configured`() {
            val localKubeconfig =
                File(tempDir, "kubeconfig").apply {
                    writeText("apiVersion: v1\nclusters: []")
                }

            val result = service.backupKubeconfig(localKubeconfig.toPath(), noBucketClusterState())

            assertThat(result.isFailure).isTrue()
            assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
            assertThat(writes).isEmpty()
        }
    }

    @Nested
    inner class BackupAll {
        @Test
        fun `should backup kubeconfig, k8s manifests, and cassandra patch when they exist`() {
            File(tempDir, Constants.K3s.LOCAL_KUBECONFIG).writeText("apiVersion: v1\nclusters: []")
            File(tempDir, Constants.K8s.MANIFEST_DIR).apply {
                mkdirs()
                File(this, "deployment.yaml").writeText("apiVersion: apps/v1")
            }
            File(tempDir, Constants.ConfigPaths.CASSANDRA_PATCH_FILE).writeText("cassandra:\n  jvm_options: -Xmx4G")
            val clusterState = createClusterState()
            val root = ClusterStoragePath.from(clusterState)

            val result = service.backupAll(tempDir.absolutePath, clusterState)

            assertThat(result.isSuccess).isTrue()
            val backupResult = result.getOrThrow()
            assertThat(backupResult.successfulTargets)
                .containsExactlyInAnyOrder(BackupTarget.KUBECONFIG, BackupTarget.K8S_MANIFESTS, BackupTarget.CASSANDRA_PATCH)
            assertThat(backupResult.filesBackedUp).isEqualTo(3) // kubeconfig + 1 manifest + cassandra.patch.yaml
            assertThat(stored(root.k8s().resolve("deployment.yaml"))).isEqualTo("apiVersion: apps/v1")
            assertThat(stored(root.cassandraPatch())).isEqualTo("cassandra:\n  jvm_options: -Xmx4G")
        }

        /**
         * `state.local.json` names a profile local to this user, so a backup never carries it.
         *
         * Control: add a `BackupTarget` entry for it; the upload list then holds its key.
         */
        @Test
        fun `backupAll uploads no state local json`() {
            File(tempDir, Constants.Workspace.LOCAL_STATE_FILE).writeText("""{"profile":"lab"}""")
            File(tempDir, Constants.K3s.LOCAL_KUBECONFIG).writeText("apiVersion: v1")

            service.backupAll(tempDir.absolutePath, createClusterState()).getOrThrow()

            assertThat(writes).isNotEmpty().noneMatch { it.endsWith(Constants.Workspace.LOCAL_STATE_FILE) }
        }

        @Test
        fun `should skip files that do not exist`() {
            val result = service.backupAll(tempDir.absolutePath, createClusterState())

            assertThat(result.isSuccess).isTrue()
            val backupResult = result.getOrThrow()
            assertThat(backupResult.successfulTargets).isEmpty()
            assertThat(backupResult.filesBackedUp).isEqualTo(0)
            assertThat(writes).isEmpty()
        }
    }

    @Nested
    inner class RestoreAll {
        @Test
        fun `should restore kubeconfig, k8s manifests, and cassandra patch when they exist in S3`() {
            val clusterState = createClusterState()
            val root = ClusterStoragePath.from(clusterState)
            storeText(root.kubeconfig(), "kube")
            storeText(root.cassandraPatch(), "patch")
            storeText(root.k8s().resolve("a.yaml"), "a")
            storeText(root.k8s().resolve("nested/b.yaml"), "b")

            val result = service.restoreAllExceptState(tempDir.absolutePath, clusterState)

            assertThat(result.isSuccess).isTrue()
            val restoreResult = result.getOrThrow()
            assertThat(restoreResult.successfulTargets)
                .containsExactlyInAnyOrder(BackupTarget.KUBECONFIG, BackupTarget.K8S_MANIFESTS, BackupTarget.CASSANDRA_PATCH)
            assertThat(restoreResult.filesRestored).isEqualTo(4)
            assertThat(File(tempDir, "kubeconfig")).hasContent("kube")
            assertThat(File(tempDir, "cassandra.patch.yaml")).hasContent("patch")
            assertThat(File(tempDir, "k8s/nested/b.yaml")).hasContent("b")
        }

        @Test
        fun `should skip files that do not exist in S3`() {
            val result = service.restoreAllExceptState(tempDir.absolutePath, createClusterState())

            assertThat(result.isSuccess).isTrue()
            val restoreResult = result.getOrThrow()
            assertThat(restoreResult.successfulTargets).isEmpty()
            assertThat(restoreResult.filesRestored).isEqualTo(0)
            assertThat(reads).isEmpty()
        }

        @Test
        fun `restoring all but the state leaves the backed-up state json in the store and out of the workspace`() {
            val clusterState = createClusterState()
            val root = ClusterStoragePath.from(clusterState)
            storeText(BackupTarget.STATE_JSON.pathProvider(root), "{}")
            storeText(root.kubeconfig(), "kube")

            val restoreResult = service.restoreAllExceptState(tempDir.absolutePath, clusterState).getOrThrow()

            assertThat(restoreResult).isEqualTo(RestoreResult(setOf(BackupTarget.KUBECONFIG), filesRestored = 1))
            assertThat(File(tempDir, BackupTarget.STATE_JSON.localPath)).doesNotExist()
            assertThat(reads).containsExactly(root.kubeconfig().getKey())
        }

        @Test
        fun `downloading the state names the backed-up file's URI, and nothing when the backup holds none`() {
            val clusterState = createClusterState()
            val statePath = BackupTarget.STATE_JSON.pathProvider(ClusterStoragePath.from(clusterState))
            val destination = File(tempDir, "staged.json").toPath()

            assertThat(service.downloadState(clusterState, destination).getOrThrow()).isNull()
            storeText(statePath, "{}")

            assertThat(service.downloadState(clusterState, destination).getOrThrow()).isEqualTo(store.uriOf(statePath))
            assertThat(destination.toFile()).hasContent("{}")
        }
    }

    /**
     * One row per backup target the per-target methods used to cover (kubeconfig, k8s manifests,
     * cassandra patch), now exercised through [ClusterBackupService.backupAll] and
     * [ClusterBackupService.restoreAllExceptState] with only that target present.
     */
    @Nested
    inner class SingleTarget {
        @ParameterizedTest(name = "backupAll uploads only {0} when it is the only file present")
        @EnumSource(value = BackupTarget::class, names = ["KUBECONFIG", "K8S_MANIFESTS", "CASSANDRA_PATCH"])
        fun `backupAll uploads only the target that exists`(target: BackupTarget) {
            val clusterState = createClusterState()
            val local = File(tempDir, target.localPath)
            if (target.isDirectory) {
                local.mkdirs()
                File(local, "deployment.yaml").writeText("apiVersion: apps/v1")
            } else {
                local.writeText("content")
            }
            val expectedS3Path = target.pathProvider(ClusterStoragePath.from(clusterState))
            val expectedKey = if (target.isDirectory) expectedS3Path.resolve("deployment.yaml") else expectedS3Path

            val result = service.backupAll(tempDir.absolutePath, clusterState)

            assertThat(result.isSuccess).isTrue()
            assertThat(result.getOrThrow().successfulTargets).containsExactly(target)
            assertThat(writes).containsExactly(expectedKey.getKey())
            assertThat(capturedEvents).anyMatch {
                (it.event as? Event.Backup.ConfigBackedUp)?.displayName == target.displayName
            }
        }

        @ParameterizedTest(name = "backupAll fails for {0} when the S3 bucket is not configured")
        @EnumSource(value = BackupTarget::class, names = ["KUBECONFIG", "K8S_MANIFESTS", "CASSANDRA_PATCH"])
        fun `backupAll fails when s3Bucket is not configured`(target: BackupTarget) {
            val local = File(tempDir, target.localPath)
            if (target.isDirectory) local.mkdirs() else local.writeText("content")

            val result = service.backupAll(tempDir.absolutePath, noBucketClusterState())

            assertThat(result.isFailure).isTrue()
            assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
            assertThat(writes).isEmpty()
        }

        @ParameterizedTest(name = "restoreAllExceptState downloads only {0} when it is the only object in S3")
        @EnumSource(value = BackupTarget::class, names = ["KUBECONFIG", "K8S_MANIFESTS", "CASSANDRA_PATCH"])
        fun `restoreAllExceptState downloads only the target that exists in S3`(target: BackupTarget) {
            val clusterState = createClusterState()
            val s3Path = target.pathProvider(ClusterStoragePath.from(clusterState))
            val restored =
                if (target.isDirectory) {
                    storeText(s3Path.resolve("deployment.yaml"), "restored")
                    File(tempDir, "${target.localPath}/deployment.yaml")
                } else {
                    storeText(s3Path, "restored")
                    File(tempDir, target.localPath)
                }

            val result = service.restoreAllExceptState(tempDir.absolutePath, clusterState)

            assertThat(result.isSuccess).isTrue()
            assertThat(result.getOrThrow().successfulTargets).containsExactly(target)
            assertThat(restored).hasContent("restored")
            assertThat(capturedEvents).anyMatch {
                (it.event as? Event.Backup.ConfigRestored)?.displayName == target.displayName
            }
        }

        /**
         * A restore target that is a link to outside the workspace is never written through: a
         * linked directory refuses the restore, and a linked file is unlinked so the download
         * lands in the workspace.
         */
        @ParameterizedTest(name = "restoreAllExceptState never writes through a {0} link to outside the workspace")
        @EnumSource(value = BackupTarget::class, names = ["KUBECONFIG", "K8S_MANIFESTS", "CASSANDRA_PATCH"])
        fun `restoreAllExceptState never writes through a link to outside the workspace`(
            target: BackupTarget,
            @TempDir outside: File,
        ) {
            val clusterState = createClusterState()
            val s3Path = target.pathProvider(ClusterStoragePath.from(clusterState))
            val local = File(tempDir, target.localPath).toPath()
            val outsideTarget = if (target.isDirectory) outside else File(outside, "owner").apply { writeText("owner") }
            Files.createSymbolicLink(local, outsideTarget.toPath())
            if (target.isDirectory) storeText(s3Path.resolve("a.yaml"), "restored") else storeText(s3Path, "restored")

            val result = service.restoreAllExceptState(tempDir.absolutePath, clusterState)

            if (target.isDirectory) {
                assertThat(result.exceptionOrNull())
                    .isInstanceOf(IllegalArgumentException::class.java)
                    .hasMessageContaining("leads outside it through a link")
                assertThat(reads).isEmpty()
                assertThat(outside.list()).isEmpty()
            } else {
                assertThat(result.isSuccess).isTrue()
                assertThat(Files.isSymbolicLink(local)).isFalse()
                assertThat(local).hasContent("restored")
                assertThat(outsideTarget).hasContent("owner")
            }
        }

        @Test
        fun `restoreAllExceptState fails when s3Bucket is not configured`() {
            val result = service.restoreAllExceptState(tempDir.absolutePath, noBucketClusterState())

            assertThat(result.isFailure).isTrue()
            assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
            assertThat(reads).isEmpty()
        }
    }

    @Nested
    inner class BackupChanged {
        @Test
        fun `should upload all files on first backup when no stored hashes exist`() {
            File(tempDir, "kubeconfig").writeText("apiVersion: v1\nclusters: []")
            File(tempDir, "cassandra.patch.yaml").writeText("cassandra:\n  jvm_options: -Xmx4G")
            val clusterState = createClusterState()
            val root = ClusterStoragePath.from(clusterState)

            val result = service.backupChanged(tempDir.absolutePath, clusterState)

            assertThat(result.isSuccess).isTrue()
            val backupResult = result.getOrThrow()
            assertThat(backupResult.filesUploaded).isEqualTo(2) // kubeconfig + cassandra.patch.yaml
            assertThat(backupResult.filesSkipped).isEqualTo(0)
            assertThat(backupResult.updatedHashes).containsOnlyKeys(
                BackupTarget.KUBECONFIG.name,
                BackupTarget.CASSANDRA_PATCH.name,
            )
            assertThat(writes).containsExactlyInAnyOrder(root.kubeconfig().getKey(), root.cassandraPatch().getKey())
        }

        @Test
        fun `should skip unchanged files when hashes match`() {
            val kubeconfigContent = "apiVersion: v1\nclusters: []"
            File(tempDir, "kubeconfig").writeText(kubeconfigContent)
            val clusterState =
                createClusterState().copy(
                    backupHashes = mapOf(BackupTarget.KUBECONFIG.name to computeHash(kubeconfigContent)),
                )

            val result = service.backupChanged(tempDir.absolutePath, clusterState)

            assertThat(result.isSuccess).isTrue()
            val backupResult = result.getOrThrow()
            assertThat(backupResult.filesUploaded).isEqualTo(0)
            assertThat(backupResult.filesSkipped).isEqualTo(1)
            assertThat(backupResult.updatedHashes).isEmpty()
            assertThat(writes).isEmpty()
        }

        @Test
        fun `should upload only changed files when some hashes differ`() {
            val kubeconfigContent = "apiVersion: v1\nclusters: []"
            File(tempDir, "kubeconfig").writeText(kubeconfigContent)
            File(tempDir, "cassandra.patch.yaml").writeText("cassandra:\n  jvm_options: -Xmx4G")
            val clusterState =
                createClusterState().copy(
                    backupHashes = mapOf(BackupTarget.KUBECONFIG.name to computeHash(kubeconfigContent)),
                )

            val result = service.backupChanged(tempDir.absolutePath, clusterState)

            assertThat(result.isSuccess).isTrue()
            val backupResult = result.getOrThrow()
            assertThat(backupResult.filesUploaded).isEqualTo(1) // Only cassandra.patch.yaml
            assertThat(backupResult.filesSkipped).isEqualTo(1) // kubeconfig unchanged
            assertThat(backupResult.updatedHashes).containsOnlyKeys(BackupTarget.CASSANDRA_PATCH.name)
            assertThat(writes).containsExactly(ClusterStoragePath.from(clusterState).cassandraPatch().getKey())
        }

        @Test
        fun `a changed directory is uploaded without progress events`() {
            File(tempDir, "k8s").mkdirs()
            File(tempDir, "k8s/deployment.yaml").writeText("apiVersion: apps/v1")
            File(tempDir, "k8s/service.yaml").writeText("apiVersion: v1")
            val clusterState = createClusterState()
            val k8s = ClusterStoragePath.from(clusterState).k8s()

            val result = service.backupChanged(tempDir.absolutePath, clusterState)

            assertThat(result.isSuccess).isTrue()
            assertThat(result.getOrThrow().updatedHashes).containsKey(BackupTarget.K8S_MANIFESTS.name)
            assertThat(writes)
                .containsExactlyInAnyOrder(k8s.resolve("deployment.yaml").getKey(), k8s.resolve("service.yaml").getKey())
            assertThat(capturedEvents.map { it.event }).noneMatch { it is Event.S3 }
        }

        @Test
        fun `should return failure when s3Bucket is not configured`() {
            File(tempDir, "kubeconfig").writeText("apiVersion: v1")

            val result = service.backupChanged(tempDir.absolutePath, noBucketClusterState())

            assertThat(result.isFailure).isTrue()
            assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
            assertThat(writes).isEmpty()
        }

        @Test
        fun `should produce consistent hashes for same file content`() {
            File(tempDir, "kubeconfig").writeText("consistent content")

            val hash1 = service.backupChanged(tempDir.absolutePath, createClusterState()).getOrThrow().updatedHashes
            val hash2 = service.backupChanged(tempDir.absolutePath, createClusterState()).getOrThrow().updatedHashes

            assertThat(hash1[BackupTarget.KUBECONFIG.name]).isNotNull().isEqualTo(hash2[BackupTarget.KUBECONFIG.name])
        }

        @Test
        fun `should produce different hashes for different file content`() {
            File(tempDir, "kubeconfig").writeText("content version 1")
            val hash1 = service.backupChanged(tempDir.absolutePath, createClusterState()).getOrThrow().updatedHashes

            File(tempDir, "kubeconfig").writeText("content version 2")
            val hash2 = service.backupChanged(tempDir.absolutePath, createClusterState()).getOrThrow().updatedHashes

            assertThat(hash1[BackupTarget.KUBECONFIG.name]).isNotEqualTo(hash2[BackupTarget.KUBECONFIG.name])
        }

        /**
         * Helper to compute SHA-256 hash of a string (matching the service's implementation).
         */
        private fun computeHash(content: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            digest.update(content.toByteArray())
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private fun noBucketClusterState(): ClusterState =
        ClusterState(
            name = "test-cluster",
            s3Bucket = null,
        )

    private fun createClusterState(): ClusterState =
        ClusterState(
            name = "test-cluster",
            s3Bucket = "easy-db-lab-test-abc12345",
        )
}
