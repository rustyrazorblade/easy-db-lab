package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.LegacyTargetRead
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.aws.AwsInfrastructure
import com.rustyrazorblade.easydblab.configuration.aws.awsStateSerializers
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

/**
 * A VPC restore records the restored cluster under this machine's active profile: the backed-up
 * `state.json` names the profile of the machine that created the cluster, and a profile name is
 * local to a machine. A backup from another location fails before anything is written into the
 * workspace. The backup is a real one in an in-memory object store, and the state file is real, so
 * the test reads what a later command would load.
 */
internal class VpcRestoreProfileTest {
    @TempDir
    lateinit var workspace: File

    @TempDir
    lateinit var scratch: File

    private val vpcService: VpcService = mock()
    private val emitted = mutableListOf<Event>()
    private val eventBus =
        EventBus().also {
            it.addListener(
                object : EventListener {
                    override fun onEvent(envelope: EventEnvelope) {
                        emitted.add(envelope.event)
                    }

                    override fun close() = Unit
                },
            )
        }
    private val objectStore = InMemoryObjectStore()
    private val format = ClusterStateFormat(awsStateSerializers, LegacyTargetRead { TestProfiles.DEFAULT_PROFILE_NAME })
    private val stateManager by lazy { ClusterStateManager(File(workspace, CLUSTER_STATE), format) }
    private val profileStore by lazy { TestProfiles.storeWith(File(scratch, "profile")) }
    private val infrastructure = AwsInfrastructure(vpcId = "vpc-1")
    private val clusterPath = ClusterStoragePath.from(ClusterState(name = "lab", clusterId = "id-1", s3Bucket = "bucket"))

    private fun service() =
        DefaultBackupRestoreService(
            vpcService,
            DefaultClusterBackupService(ObjectStoreFiles(objectStore, eventBus), eventBus),
            stateManager,
            eventBus,
            DefaultClusterConfigurationService(profileStore, eventBus, DirectSshRoute(SSH_PORT)),
            format,
        ) { TestProfiles.targetOf(profileStore.load()) }

    @BeforeEach
    fun vpcTags() {
        whenever(vpcService.getVpcTags("vpc-1")).thenReturn(
            mapOf("ClusterId" to "id-1", "Name" to "lab", Constants.Vpc.BUCKET_TAG_KEY to "bucket"),
        )
    }

    /** The backup holds a `state.json` written under [target] on the machine that created the cluster, and an env.sh. */
    private fun backupHolds(target: Target) {
        val backedUp = File(scratch, CLUSTER_STATE)
        ClusterStateManager(backedUp, format).replace(ClusterState(name = "lab", clusterId = "id-1", target = target))
        objectStore.put(backedUp, BackupTarget.STATE_JSON.pathProvider(clusterPath))
        objectStore.put(BACKED_UP_ENV.toByteArray(), BackupTarget.ENV_SCRIPT.pathProvider(clusterPath), "text/plain")
    }

    private fun workspaceFiles(): Map<String, String> =
        workspace
            .walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(workspace).path to it.readText() }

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
    fun `a backup from another location fails naming both locations and leaves the workspace as it was`(profile: String) {
        backupHolds(TestProfiles.awsTarget(region = "eu-west-1", name = profile, infrastructure = infrastructure))
        File(workspace, "notes.txt").writeText("the owner's notes")
        val before = workspaceFiles()

        assertThatThrownBy { service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("aws eu-west-1")
            .hasMessageContaining("aws ${TestProfiles.REGION}")
            .hasMessageContaining("Restore it with a profile whose destination is at aws eu-west-1")
            .hasMessageNotContaining("new workspace")

        assertThat(emitted.filterIsInstance<Event.Backup.RestoreLocationMismatch>()).containsExactly(
            Event.Backup.RestoreLocationMismatch(
                backupProfile = profile,
                backupLocation = "aws eu-west-1",
                activeProfile = TestProfiles.DEFAULT_PROFILE_NAME,
                activeLocation = "aws ${TestProfiles.REGION}",
            ),
        )
        assertThat(emitted).noneMatch { it is Event.Backup.RestoreStarting }
        assertThat(workspaceFiles()).isEqualTo(before)
    }

    @Test
    fun `a backed-up state that cannot be read fails naming its place in the backup and leaves the workspace as it was`() {
        val statePath = BackupTarget.STATE_JSON.pathProvider(clusterPath)
        objectStore.put("""{ "name": "lab" }""".toByteArray(), statePath, "application/json")
        File(workspace, "notes.txt").writeText("the owner's notes")
        val before = workspaceFiles()

        assertThatThrownBy { service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow() }
            .hasMessageContaining("backed-up state.json at $statePath")
            .hasMessageContaining("no target and no region")
            .hasMessageContaining("run 'init' in a new workspace")
            .hasMessageNotContaining(Constants.ClusterStateFile.RESTORE_STAGING_PREFIX)
        assertThat(workspaceFiles()).isEqualTo(before)
    }

    @Test
    fun `a backed-up state that decodes but is refused keeps the refusal's own message`() {
        val statePath = BackupTarget.STATE_JSON.pathProvider(clusterPath)
        val valid = File(scratch, CLUSTER_STATE)
        ClusterStateManager(valid, format).replace(ClusterState(name = "lab", clusterId = "id-1", target = TestProfiles.awsTarget()))
        val badName = valid.readText().replace("\"lab\"", "\"not a name\"")
        assertThat(badName).contains("\"not a name\"")
        objectStore.put(badName.toByteArray(), statePath, "application/json")

        assertThatThrownBy { service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow() }
            .hasMessageContaining("backed-up state.json at $statePath")
            .hasMessageContaining("Invalid cluster name 'not a name'")
        assertThat(workspaceFiles()).isEmpty()
    }

    @Test
    fun `a backed-up state whose target is null fails before anything is written`() {
        val statePath = BackupTarget.STATE_JSON.pathProvider(clusterPath)
        val valid = File(scratch, CLUSTER_STATE)
        ClusterStateManager(valid, format).replace(ClusterState(name = "lab", clusterId = "id-1", target = TestProfiles.awsTarget()))
        val tree = Json.parseToJsonElement(valid.readText()).jsonObject
        val nullTarget = JsonObject(tree + ("target" to JsonNull)).toString()
        objectStore.put(nullTarget.toByteArray(), statePath, "application/json")
        objectStore.put(BACKED_UP_ENV.toByteArray(), BackupTarget.ENV_SCRIPT.pathProvider(clusterPath), "text/plain")

        assertThatThrownBy { service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow() }
            .hasMessageContaining("backed-up state.json at $statePath")
            .hasMessageContaining("records no target")
            .hasMessageContaining("run 'init' in a new workspace")
        assertThat(workspaceFiles()).isEmpty()
        assertThat(emitted).noneMatch { it is Event.Backup.RestoreStarting }
    }

    private companion object {
        const val SSH_PORT = 22
        const val BACKED_UP_ENV = "# env.sh from the backup\n"
    }
}
