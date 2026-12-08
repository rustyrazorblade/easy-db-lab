package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.LegacyTargetRead
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.aws.AwsInfrastructure
import com.rustyrazorblade.easydblab.configuration.aws.awsStateSerializers
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

/**
 * A VPC restore records the restored cluster under this machine's active profile: the backed-up
 * `state.json` names the profile of the machine that created the cluster, and a profile name is
 * local to a machine. The state file is real, so the test reads what a later command would load.
 */
internal class VpcRestoreProfileTest {
    @TempDir
    lateinit var workspace: File

    private val vpcService: VpcService = mock()
    private val backupService: ClusterBackupService = mock()
    private val format = ClusterStateFormat(awsStateSerializers, LegacyTargetRead { TestProfiles.DEFAULT_PROFILE_NAME })
    private val stateFile by lazy { File(workspace, CLUSTER_STATE) }
    private val stateManager by lazy { ClusterStateManager(stateFile, format) }
    private val profileStore by lazy { TestProfiles.storeWith(File(workspace, "profile")) }
    private val infrastructure = AwsInfrastructure(vpcId = "vpc-1")

    private fun service() =
        DefaultBackupRestoreService(
            vpcService,
            backupService,
            stateManager,
            EventBus(),
            DefaultClusterConfigurationService(profileStore, EventBus(), DirectSshRoute(SSH_PORT)),
        ) { TestProfiles.targetOf(profileStore.load()) }

    /** The backup restores a `state.json` written on the machine that created the cluster under [target]. */
    private fun backupHolds(target: Target) {
        whenever(vpcService.getVpcTags("vpc-1")).thenReturn(
            mapOf("ClusterId" to "id-1", "Name" to "lab", Constants.Vpc.BUCKET_TAG_KEY to "bucket"),
        )
        doAnswer {
            ClusterStateManager(stateFile, format).replace(ClusterState(name = "lab", clusterId = "id-1", target = target))
            Result.success(RestoreResult(successfulTargets = setOf(BackupTarget.STATE_JSON), filesRestored = 1))
        }.whenever(backupService).restoreAll(any(), any())
    }

    @Test
    fun `a backup written under another profile name is restored under the active profile, keeping its infrastructure`() {
        backupHolds(TestProfiles.awsTarget(name = "laptop", infrastructure = infrastructure))

        val restored = service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow().clusterState

        val expected = TestProfiles.awsTarget(name = TestProfiles.DEFAULT_PROFILE_NAME, infrastructure = infrastructure)
        assertThat(restored.target).isEqualTo(expected)
        assertThat(stateManager.load().target).isEqualTo(expected)
    }

    @ParameterizedTest
    @ValueSource(strings = ["laptop", TestProfiles.DEFAULT_PROFILE_NAME])
    fun `a backup from another location fails naming both locations, whatever its profile name`(profile: String) {
        backupHolds(TestProfiles.awsTarget(region = "eu-west-1", name = profile, infrastructure = infrastructure))

        assertThatThrownBy { service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("eu-west-1")
            .hasMessageContaining(TestProfiles.REGION)
        assertThat(stateManager.load().target?.profile).isEqualTo(profile)
    }

    private companion object {
        const val SSH_PORT = 22
    }
}
