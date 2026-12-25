package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.LegacyTargetRead
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.aws.AwsInfrastructure
import com.rustyrazorblade.easydblab.configuration.aws.awsStateSerializers
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verifyNoInteractions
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
    private val format = ClusterStateFormat(awsStateSerializers, LegacyTargetRead())
    private val stateManager by lazy { ClusterStateManager(File(workspace, CLUSTER_STATE), format) }
    private val profileStore by lazy { TestProfiles.storeWith(File(scratch, "profile")) }
    private val infrastructure = AwsInfrastructure(vpcId = "vpc-1")
    private val clusterPath = ClusterStoragePath.from(ClusterState(name = "lab", clusterId = "id-1", s3Bucket = "bucket"))

    private fun service(manager: ClusterStateManager = stateManager) =
        DefaultBackupRestoreService(
            vpcService,
            DefaultClusterBackupService(ObjectStoreFiles(objectStore, eventBus), eventBus),
            manager,
            eventBus,
            DefaultClusterConfigurationService(profileStore, eventBus, DirectSshRoute(SSH_PORT)),
            format,
            RestoringProfile(ActiveProfile(RESTORING_PROFILE, ProfileSource.ACCOUNT_DEFAULT)) { profileStore.load().destination.location },
        )

    @BeforeEach
    fun vpcTags() {
        whenever(vpcService.getVpcTags("vpc-1")).thenReturn(
            mapOf("ClusterId" to "id-1", "Name" to "lab", Constants.Vpc.BUCKET_TAG_KEY to "bucket"),
        )
    }

    /**
     * The backup holds a `state.json` written under [target] on the machine that created the cluster,
     * and an env.sh. With [backupProfile], its target also records that profile name, as a release
     * before `state.local.json` wrote it.
     */
    private fun backupHolds(
        target: Target,
        backupProfile: String? = null,
    ) {
        val backedUp = File(scratch, CLUSTER_STATE)
        ClusterStateManager(backedUp, format).replace(ClusterState(name = "lab", clusterId = "id-1", target = target))
        if (backupProfile != null) {
            val tree = Json.parseToJsonElement(backedUp.readText()).jsonObject
            val withProfile = JsonObject(tree.getValue("target").jsonObject + ("profile" to JsonPrimitive(backupProfile)))
            backedUp.writeText(JsonObject(tree + ("target" to withProfile)).toString())
        }
        objectStore.put(backedUp, BackupTarget.STATE_JSON.pathProvider(clusterPath))
        objectStore.put(BACKED_UP_ENV.toByteArray(), BackupTarget.ENV_SCRIPT.pathProvider(clusterPath), "text/plain")
    }

    private fun workspaceFiles(): Map<String, String> =
        workspace
            .walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(workspace).path to it.readText() }

    /** Control: write the backup's profile name; the workspace file then names `laptop`. */
    @Test
    fun `a restore writes state local json with the restoring user's profile, keeping the infrastructure`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure), backupProfile = "laptop")

        val restored = service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow().clusterState

        val expected = TestProfiles.awsTarget(infrastructure = infrastructure)
        assertThat(restored.target).isEqualTo(expected)
        assertThat(stateManager.load().target).isEqualTo(expected)
        assertThat(WorkspaceLocalStateFile(workspace).read()).isEqualTo(StoredProfileName.Found(RESTORING_PROFILE))
    }

    /**
     * `state.local.json` is written before `state.json`, so a workspace never holds a cluster
     * without its profile.
     *
     * Control: save `state.json` first; the profile is then absent when the save runs.
     */
    @Test
    fun `a restore writes state local json before it saves state json`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        val recordingSave = spy(stateManager)
        var profileAtSave: StoredProfileName? = null
        doAnswer {
            profileAtSave = WorkspaceLocalStateFile(workspace).read()
            it.callRealMethod()
        }.whenever(recordingSave).replace(any())

        service(recordingSave).restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow()

        assertThat(profileAtSave).isEqualTo(StoredProfileName.Found(RESTORING_PROFILE))
    }

    /** Control: skip the delete after a failed save; the new `state.local.json` is then left behind. */
    @Test
    fun `a restore whose state save fails leaves no state local json`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        val failingSave = spy(stateManager)
        doThrow(IllegalStateException("disk full")).whenever(failingSave).replace(any())

        assertThatThrownBy { service(failingSave).restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow() }
            .hasMessageContaining("disk full")

        assertThat(WorkspaceLocalStateFile(workspace).read()).isEqualTo(StoredProfileName.Absent)
        assertThat(File(workspace, CLUSTER_STATE)).doesNotExist()
    }

    /**
     * A forced restore over a workspace bound to the restoring profile keeps that profile and the
     * old `state.json` when the save fails, so that `state.json` is never left without its profile.
     *
     * Control: delete the file after a failed save whatever it held; the profile is then gone.
     */
    @Test
    fun `a forced restore whose state save fails keeps the workspace's profile`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        stateManager.replace(ClusterState(name = "old-cluster", target = TestProfiles.awsTarget()))
        WorkspaceLocalStateFile(workspace).write(RESTORING_PROFILE)
        val failingSave = spy(stateManager)
        doThrow(IllegalStateException("disk full")).whenever(failingSave).replace(any())

        assertThatThrownBy {
            service(failingSave).restoreFromVpc("vpc-1", workspace.absolutePath, force = true).getOrThrow()
        }.hasMessageContaining("disk full")

        assertThat(WorkspaceLocalStateFile(workspace).read()).isEqualTo(StoredProfileName.Found(RESTORING_PROFILE))
        assertThat(stateManager.load().name).isEqualTo("old-cluster")
    }

    /** Control: refuse every forced restore into a workspace that holds a `state.json`; this restore then fails. */
    @Test
    fun `a forced restore into a workspace bound to the restoring profile restores and keeps the profile`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        stateManager.replace(ClusterState(name = "old-cluster", target = TestProfiles.awsTarget()))
        WorkspaceLocalStateFile(workspace).write(RESTORING_PROFILE)

        service().restoreFromVpc("vpc-1", workspace.absolutePath, force = true).getOrThrow()

        assertThat(stateManager.load().name).isEqualTo("lab")
        assertThat(WorkspaceLocalStateFile(workspace).read()).isEqualTo(StoredProfileName.Found(RESTORING_PROFILE))
    }

    /**
     * A forced restore into a workspace that holds a `state.json` never rebinds it: a workspace's
     * profile never changes. Another profile, a missing `state.local.json` or one that cannot be read
     * fails before the restore reads the VPC or writes anything, with the refusal the row names.
     *
     * Control: remove the bound check from the restore; every row restores and rewrites the
     * workspace's profile.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["another profile", "missing", "unreadable"])
    fun `a forced restore into a workspace bound to another profile, or with no readable profile, changes nothing`(row: String) {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        stateManager.replace(ClusterState(name = "old-cluster", target = TestProfiles.awsTarget()))
        val local = File(workspace, Constants.Workspace.LOCAL_STATE_FILE)
        when (row) {
            "another profile" -> WorkspaceLocalStateFile(workspace).write("old")
            "unreadable" -> local.writeText("{ not json")
        }
        val before = workspaceFiles()

        assertThatThrownBy {
            service().restoreFromVpc("vpc-1", workspace.absolutePath, force = true).getOrThrow()
        }.isInstanceOf(CommandFailedException::class.java)
            .hasMessageNotContaining("delete")
            .hasMessageNotContaining("'clean'")

        val refusal = emitted.single()
        when (row) {
            "another profile" ->
                assertThat(refusal).isEqualTo(
                    Event.Backup.RestoreIntoBoundWorkspace("old", RESTORING_PROFILE, ProfileSource.ACCOUNT_DEFAULT),
                )
            "missing" -> assertThat(refusal).isEqualTo(Event.Setup.WorkspaceProfileMissing(local.absolutePath))
            else -> assertThat(refusal).isInstanceOf(Event.Setup.ProfileFileUnreadable::class.java)
        }
        assertThat(workspaceFiles()).isEqualTo(before)
        verifyNoInteractions(vpcService)
    }

    /**
     * When putting the profile back fails too, the save's failure stays the one reported and the
     * undo's failure rides on it as suppressed.
     *
     * Control: let the undo's failure escape; the restore then fails with it instead of `disk full`.
     */
    @Test
    fun `a failed undo is suppressed on the save failure`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        stateManager.replace(ClusterState(name = "old-cluster", target = TestProfiles.awsTarget()))
        WorkspaceLocalStateFile(workspace).write(RESTORING_PROFILE)
        val failingSave = spy(stateManager)
        doAnswer {
            // The undo's write then cannot replace the file: a non-empty directory holds its name.
            val local = File(workspace, Constants.Workspace.LOCAL_STATE_FILE)
            local.delete()
            local.mkdirs()
            File(local, "keep").writeText("blocks the rename")
            error("disk full")
        }.whenever(failingSave).replace(any())

        assertThatThrownBy {
            service(failingSave).restoreFromVpc("vpc-1", workspace.absolutePath, force = true).getOrThrow()
        }.hasMessageContaining("disk full")
            .satisfies({ thrown ->
                assertThat(thrown.suppressed.toList()).singleElement().satisfies({ undo ->
                    assertThat(undo).isInstanceOf(java.io.IOException::class.java)
                    assertThat(undo.message).contains(Constants.Workspace.LOCAL_STATE_FILE)
                })
            })
    }

    /**
     * A `state.local.json` that cannot be written fails the restore before `state.json` is saved.
     *
     * Control: save `state.json` first; it then exists with no profile beside it.
     */
    @Test
    fun `a restore whose state local json write fails saves no state json`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        File(workspace, Constants.Workspace.LOCAL_STATE_FILE).mkdirs()
        File(workspace, "${Constants.Workspace.LOCAL_STATE_FILE}/keep").writeText("blocks the rename")

        assertThatThrownBy { service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow() }

        assertThat(File(workspace, CLUSTER_STATE)).doesNotExist()
    }

    /**
     * The workspace held a `state.local.json` from an earlier cluster; the restore replaces it, and
     * the target check that runs next in the same process reads the new one.
     *
     * Control: skip the restore's `state.local.json` write; the stale `old` then fails the check
     * against the active `lab`.
     */
    @Test
    fun `a VPC restore that writes state local json, then verify, passes in one run`() {
        WorkspaceLocalStateFile(workspace).write("old")
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        val active = ActiveProfile(RESTORING_PROFILE, ProfileSource.ENVIRONMENT)
        val check =
            WorkspaceTargetCheck(
                stateManager,
                profileStore,
                ProfileAccess(profileStore::load),
                eventBus,
                ProfileFileCheck(workspace, File(scratch, "user")),
                WorkspaceLocalStateFile(workspace),
            ) { active }

        service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow()

        assertThatCode { check.verify() }.doesNotThrowAnyException()
    }

    /** Control: `ignoreUnknownKeys = false` in the state format; the backup's `target.profile` then fails the read. */
    @Test
    fun `a backup with target profile restores and the saved file has no profile key`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure), backupProfile = "laptop")

        service().restoreFromVpc("vpc-1", workspace.absolutePath).getOrThrow()

        val saved = Json.parseToJsonElement(File(workspace, CLUSTER_STATE).readText()).jsonObject
        assertThat(saved.getValue("target").jsonObject).doesNotContainKey("profile")
    }

    /**
     * The refusal records whether the workspace is bound, which picks its remedy: a bound workspace
     * keeps its profile, so only an unbound one may be restored with another profile.
     *
     * Control: record every workspace as bound; the unbound rows fail.
     */
    @ParameterizedTest(name = "backup profile {0}, workspace bound {1}")
    @CsvSource("laptop, false", "$RESTORING_PROFILE, false", "$RESTORING_PROFILE, true")
    fun `a backup from another location fails naming both locations and leaves the workspace as it was`(
        profile: String,
        bound: Boolean,
    ) {
        backupHolds(TestProfiles.awsTarget(region = "eu-west-1", infrastructure = infrastructure), backupProfile = profile)
        if (bound) {
            stateManager.replace(ClusterState(name = "old-cluster", target = TestProfiles.awsTarget()))
            WorkspaceLocalStateFile(workspace).write(RESTORING_PROFILE)
        }
        File(workspace, "notes.txt").writeText("the owner's notes")
        val before = workspaceFiles()

        assertThatThrownBy { service().restoreFromVpc("vpc-1", workspace.absolutePath, force = bound).getOrThrow() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("aws eu-west-1")
            .hasMessageContaining("aws ${TestProfiles.REGION}")
            .hasMessageContaining("Restore it with a profile whose destination is at aws eu-west-1")
            .hasMessageNotContaining("new workspace")

        assertThat(emitted.filterIsInstance<Event.Backup.RestoreLocationMismatch>()).containsExactly(
            Event.Backup.RestoreLocationMismatch(
                backupLocation = "aws eu-west-1",
                activeProfile = RESTORING_PROFILE,
                activeSource = ProfileSource.ACCOUNT_DEFAULT,
                activeLocation = "aws ${TestProfiles.REGION}",
                workspaceBound = bound,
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

        /** The active profile of the user who restores, never the backup's. */
        const val RESTORING_PROFILE = "lab"
        const val BACKED_UP_ENV = "# env.sh from the backup\n"
    }
}
