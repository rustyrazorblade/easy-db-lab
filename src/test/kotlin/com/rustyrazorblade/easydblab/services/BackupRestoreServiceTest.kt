package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.NetworkMode
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.proxy.ProxyEnv
import com.rustyrazorblade.easydblab.proxy.ProxyEnvFile
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File

/**
 * Tests for BackupRestoreService.
 *
 * This service coordinates VpcService and ClusterBackupService
 * to provide unified backup/restore operations.
 */
internal class BackupRestoreServiceTest {
    private val mockVpcService: VpcService = mock()
    private val mockClusterBackupService: ClusterBackupService = mock()

    @TempDir
    lateinit var tempDir: File

    private lateinit var service: BackupRestoreService

    private val profileStore by lazy { TestProfiles.storeWith(File(tempDir, "profile")) }

    @BeforeEach
    fun setUp() {
        val eventBus = EventBus()
        service =
            DefaultBackupRestoreService(
                mockVpcService,
                mockClusterBackupService,
                ClusterStateManager(File(tempDir, CLUSTER_STATE), awsStateFormat()),
                eventBus,
                DefaultClusterConfigurationService(profileStore, eventBus, DirectSshRoute(22)),
                awsStateFormat(),
            ) { TestProfiles.targetOf(profileStore.load()) }
    }

    /**
     * VPC restores run against a real backup service over an in-memory object store and a real
     * `state.json`, so each test reads what the workspace holds afterwards.
     */
    @Nested
    inner class RestoreFromVpc {
        private val vpcId = "vpc-12345"
        private val objectStore = InMemoryObjectStore()
        private val eventBus = EventBus()
        private val stateManager by lazy { ClusterStateManager(File(tempDir, CLUSTER_STATE), awsStateFormat()) }
        private val clusterPath =
            ClusterStoragePath.from(ClusterState(name = "test-cluster", clusterId = "test-cluster-id", s3Bucket = "test-bucket"))

        private fun vpcRestore() =
            DefaultBackupRestoreService(
                mockVpcService,
                DefaultClusterBackupService(ObjectStoreFiles(objectStore, eventBus), eventBus),
                stateManager,
                eventBus,
                DefaultClusterConfigurationService(profileStore, eventBus, DirectSshRoute(22)),
                awsStateFormat(),
            ) { TestProfiles.targetOf(profileStore.load()) }

        private fun vpcTagged(tags: Map<String, String> = FULL_TAGS) {
            whenever(mockVpcService.getVpcTags(vpcId)).thenReturn(tags)
        }

        /** The backup holds [state] as its `state.json`. */
        private fun backupHolds(state: ClusterState) {
            val file = File(tempDir, "backed-up-$CLUSTER_STATE")
            ClusterStateManager(file, awsStateFormat()).replace(state)
            objectStore.put(file, BackupTarget.STATE_JSON.pathProvider(clusterPath))
            file.delete()
        }

        private fun backupHoldsKubeconfig() {
            objectStore.put("kubeconfig".toByteArray(), BackupTarget.KUBECONFIG.pathProvider(clusterPath), "text/plain")
        }

        @Test
        fun `should restore state and files from S3 via VPC tags`() {
            vpcTagged()
            val backedUp = createClusterState(s3Bucket = "test-bucket")
            backupHolds(backedUp)
            backupHoldsKubeconfig()

            val vpcRestoreResult = vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath).getOrThrow()

            assertThat(vpcRestoreResult.clusterState).isEqualTo(backedUp)
            assertThat(stateManager.load()).isEqualTo(backedUp)
            assertThat(vpcRestoreResult.restoreResult)
                .isEqualTo(RestoreResult(setOf(BackupTarget.KUBECONFIG, BackupTarget.STATE_JSON), filesRestored = 2))
            assertThat(File(tempDir, BackupTarget.KUBECONFIG.localPath)).hasContent("kubeconfig")
        }

        @Test
        fun `a restored workspace gets the tool wrappers and the cluster's Tailscale flag`() {
            vpcTagged()
            backupHolds(createClusterState(s3Bucket = "test-bucket").copy(networkMode = NetworkMode.Tailscale))

            vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath).getOrThrow()

            assertThat(ProxyEnvFile(tempDir).read()).isEqualTo(ProxyEnv(networkMode = NetworkMode.Tailscale, tunnel = null))
            assertThat(File(tempDir, Constants.ToolWrappers.DIRECTORY).list())
                .containsExactlyInAnyOrderElementsOf(
                    Constants.ToolWrappers.WRAPPED_TOOLS + Constants.ToolWrappers.TUNNEL_SCRIPT + Constants.ToolWrappers.KIT_LIBRARY +
                        Constants.ToolWrappers.MARKER,
                )
        }

        @Test
        fun `a restored workspace gets an sshConfig for this machine that reaches every restored host`() {
            vpcTagged()
            backupHolds(createClusterState(s3Bucket = "test-bucket"))

            vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath).getOrThrow()

            val sshConfig = File(tempDir, "sshConfig").readText()
            assertThat(sshConfig)
                .contains("IdentityFile ${profileStore.sshKeyPath}")
                .contains("Host db0")
                .contains("Hostname 1.2.3.4")
            assertThat(File(tempDir, "env.sh")).exists()
        }

        @Test
        fun `should fail when VPC has no bucket tag`() {
            vpcTagged(FULL_TAGS - Constants.Vpc.BUCKET_TAG_KEY)
            backupHolds(createClusterState(s3Bucket = "test-bucket"))

            val result = vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath)

            assertThat(result.exceptionOrNull()?.message).contains("cannot restore without S3 bucket")
            assertThat(stateManager.exists()).isFalse()
        }

        @Test
        fun `should fail when state exists and force is false`() {
            val existing = createClusterState(s3Bucket = "local-bucket")
            stateManager.replace(existing)

            val result = vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath, force = false)

            assertThat(result.exceptionOrNull()?.message).contains("state.json already exists")
            verify(mockVpcService, never()).getVpcTags(any())
            assertThat(stateManager.load()).isEqualTo(existing)
        }

        @Test
        fun `should overwrite state when force is true`() {
            stateManager.replace(createClusterState(s3Bucket = "local-bucket"))
            vpcTagged()
            val backedUp = createClusterState(s3Bucket = "test-bucket")
            backupHolds(backedUp)

            val result = vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath, force = true).getOrThrow()

            assertThat(result.clusterState).isEqualTo(backedUp)
            assertThat(stateManager.load()).isEqualTo(backedUp)
        }

        @Test
        fun `should use bootstrap state when state json not in S3`() {
            vpcTagged()
            backupHoldsKubeconfig()

            val vpcRestoreResult = vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath).getOrThrow()

            assertThat(vpcRestoreResult.clusterState.name).isEqualTo("test-cluster")
            assertThat(vpcRestoreResult.clusterState.clusterId).isEqualTo("test-cluster-id")
            assertThat(vpcRestoreResult.restoreResult).isEqualTo(RestoreResult(setOf(BackupTarget.KUBECONFIG), filesRestored = 1))
            assertThat(stateManager.load()).isEqualTo(vpcRestoreResult.clusterState)
        }

        @Test
        fun `a forced restore with no state in the backup replaces the local state with the bootstrap state`() {
            stateManager.replace(createClusterState(s3Bucket = "local-bucket"))
            vpcTagged()

            val restored = vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath, force = true).getOrThrow().clusterState

            assertThat(restored.s3Bucket).isEqualTo("test-bucket")
            assertThat(stateManager.load()).isEqualTo(restored)
        }

        @Test
        fun `should fail when VPC has no ClusterId tag`() {
            vpcTagged(mapOf("Name" to "test-cluster"))

            val result = vpcRestore().restoreFromVpc(vpcId, tempDir.absolutePath)

            assertThat(result.exceptionOrNull()?.message).contains("missing the ClusterId tag")
        }
    }

    @Nested
    inner class BackupAll {
        @Test
        fun `should delegate to ClusterBackupService`() {
            // Given
            val clusterState = createClusterState(s3Bucket = "test-bucket")
            val backupResult =
                BackupResult(
                    successfulTargets = setOf(BackupTarget.KUBECONFIG),
                    filesBackedUp = 1,
                )
            whenever(mockClusterBackupService.backupAll(any(), eq(clusterState)))
                .thenReturn(Result.success(backupResult))

            // When
            val result = service.backupAll(tempDir.absolutePath, clusterState)

            // Then
            assertThat(result.isSuccess).isTrue()
            assertThat(result.getOrThrow()).isEqualTo(backupResult)
            verify(mockClusterBackupService).backupAll(tempDir.absolutePath, clusterState)
        }
    }

    @Nested
    inner class BackupChanged {
        @Test
        fun `should delegate to ClusterBackupService`() {
            // Given
            val clusterState = createClusterState(s3Bucket = "test-bucket")
            val incrementalResult =
                IncrementalBackupResult(
                    filesChecked = 3,
                    filesUploaded = 2,
                    filesSkipped = 1,
                    updatedHashes = mapOf("kubeconfig" to "hash1"),
                )
            whenever(mockClusterBackupService.backupChanged(any(), eq(clusterState)))
                .thenReturn(Result.success(incrementalResult))

            // When
            val result = service.backupChanged(tempDir.absolutePath, clusterState)

            // Then
            assertThat(result.isSuccess).isTrue()
            assertThat(result.getOrThrow()).isEqualTo(incrementalResult)
            verify(mockClusterBackupService).backupChanged(tempDir.absolutePath, clusterState)
        }
    }

    @Nested
    inner class RestoreAll {
        @Test
        fun `should delegate to ClusterBackupService`() {
            // Given
            val clusterState = createClusterState(s3Bucket = "test-bucket")
            val restoreResult =
                RestoreResult(
                    successfulTargets = setOf(BackupTarget.KUBECONFIG, BackupTarget.CASSANDRA_PATCH),
                    filesRestored = 2,
                )
            whenever(mockClusterBackupService.restoreAll(any(), eq(clusterState)))
                .thenReturn(Result.success(restoreResult))

            // When
            val result = service.restoreAll(tempDir.absolutePath, clusterState)

            // Then
            assertThat(result.isSuccess).isTrue()
            assertThat(result.getOrThrow()).isEqualTo(restoreResult)
            verify(mockClusterBackupService).restoreAll(tempDir.absolutePath, clusterState)
        }
    }

    private fun createClusterState(s3Bucket: String? = "test-bucket"): ClusterState =
        ClusterState(
            name = "test-cluster",
            s3Bucket = s3Bucket,
            clusterId = "test-cluster-id",
            target = TestProfiles.awsTarget(),
            hosts =
                mapOf(
                    ServerType.Database to
                        listOf(
                            ClusterHost("1.2.3.4", "10.0.1.10", "db0", "us-west-2a"),
                        ),
                ),
        )

    private companion object {
        val FULL_TAGS =
            mapOf(
                "ClusterId" to "test-cluster-id",
                "Name" to "test-cluster",
                Constants.Vpc.BUCKET_TAG_KEY to "test-bucket",
            )
    }
}
