package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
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

    private val userDirectory: File get() = File(scratch, "user")
    private val accountDefault: AccountDefaultProfile get() = AccountDefaultProfile(userDirectory)
    private val localState: WorkspaceLocalStateFile get() = WorkspaceLocalStateFile(workspace)
    private val localBinding: File get() = File(workspace, Constants.Workspace.LOCAL_STATE_FILE)
    private val workspaceBinding: WorkspaceBinding
        get() = WorkspaceBinding(eventBus, localState, stateManager, TestProfiles.saved(File(scratch, "profiles")))

    /** The profile of the user who restores: from `EASY_DB_LAB_PROFILE`, never the account default. */
    private val restoring = ActiveProfile(RESTORING_PROFILE, ProfileSource.ENVIRONMENT)

    private fun service(
        manager: ClusterStateManager = stateManager,
        active: ActiveProfile = restoring,
        backupService: ClusterBackupService = DefaultClusterBackupService(ObjectStoreFiles(objectStore, eventBus), eventBus),
    ) = DefaultBackupRestoreService(
        vpcService,
        backupService,
        manager,
        eventBus,
        DefaultClusterConfigurationService(profileStore, eventBus, DirectSshRoute(SSH_PORT)),
        format,
        RestoreBinding(
            WorkspaceBinding(eventBus, localState, manager, TestProfiles.saved(File(scratch, "profiles"))),
            ProfileFileCheck(userDirectory),
            eventBus,
            active,
        ) { profileStore.load().destination.location },
    )

    @BeforeEach
    fun vpcTags() {
        whenever(vpcService.getVpcTags("vpc-1")).thenReturn(
            mapOf("ClusterId" to "id-1", "Name" to "lab", Constants.Vpc.BUCKET_TAG_KEY to "bucket"),
        )
        accountDefault.write("acct")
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

    /**
     * An unbound restore binds the restoring profile, not the account default and not the backup's,
     * before it restores the other files, and saves `state.json` only after them: a failed download
     * never leaves a `state.json` without its other files.
     *
     * Controls: bind the account-default name (the file names `acct`); save `state.json` before the
     * other files (they then see it).
     */
    @Test
    fun `an unbound restore binds the restoring profile, restores the other files, then saves the state`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure), backupProfile = "laptop")
        var seen: Pair<StoredProfileName, Boolean>? = null
        val real = DefaultClusterBackupService(ObjectStoreFiles(objectStore, eventBus), eventBus)
        val recording =
            object : ClusterBackupService by real {
                override fun restoreAllExceptState(
                    workingDirectory: String,
                    clusterState: ClusterState,
                ): Result<RestoreResult> {
                    seen = localState.read() to stateManager.exists()
                    return real.restoreAllExceptState(workingDirectory, clusterState)
                }
            }

        val restored = service(backupService = recording).restoreFromVpc("vpc-1").getOrThrow().clusterState

        val expected = TestProfiles.awsTarget(infrastructure = infrastructure)
        assertThat(restored.target).isEqualTo(expected)
        assertThat(stateManager.load().target).isEqualTo(expected)
        assertThat(seen).isEqualTo(StoredProfileName.Found(RESTORING_PROFILE) to false)
        assertThat(emitted.filterIsInstance<Event.Setup.WorkspaceBound>())
            .containsExactly(Event.Setup.WorkspaceBound(workspace.absolutePath, RESTORING_PROFILE, ProfileSource.ENVIRONMENT))
    }

    /**
     * A `default-profile` that cannot be read decided the profile, so the restore refuses before the
     * VPC lookup and binds nothing: it would otherwise bind the built-in `default`.
     *
     * Control: drop `refuseUnreadableAccountDefault` from `requireBindable`; the file then names `default`.
     */
    @Test
    fun `an unreadable default-profile refuses the restore before the lookup and binds nothing`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        accountDefault.file.writeText("not a name!\n")

        assertThatThrownBy {
            service(active = ActiveProfile(ActiveProfile.BUILT_IN.name, ProfileSource.ACCOUNT_DEFAULT))
                .restoreFromVpc("vpc-1")
                .getOrThrow()
        }.isInstanceOf(CommandFailedException::class.java)

        assertThat(emitted.single()).isInstanceOf(Event.Setup.ProfileFileUnreadable::class.java)
        assertThat(localBinding).doesNotExist()
        verifyNoInteractions(vpcService)
    }

    /**
     * A restore never rebinds a workspace. Bound to another profile, a `state.json` with no binding,
     * or a binding that cannot be read, refuses before the restore reads the VPC or writes anything,
     * with the refusal the row names, and never says to delete or `clean`.
     *
     * Control: run `requireBindable` after the lookup; every row reads the VPC.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["another profile", "missing", "unreadable"])
    fun `a restore into a workspace bound to another profile, or with no readable binding, changes nothing`(row: String) {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        stateManager.replace(ClusterState(name = "old-cluster", target = TestProfiles.awsTarget()))
        when (row) {
            "another profile" -> localState.bind("old")
            "unreadable" -> localBinding.writeText("{ not json")
        }
        val before = workspaceFiles()

        assertThatThrownBy { service().restoreFromVpc("vpc-1").getOrThrow() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageNotContaining("delete")
            .hasMessageNotContaining("'clean'")

        val refusal = emitted.single()
        when (row) {
            "another profile" ->
                assertThat(refusal).isEqualTo(
                    Event.Setup.WorkspaceBindingRefused(
                        workspace.absolutePath,
                        "old",
                        RESTORING_PROFILE,
                        ProfileSource.ENVIRONMENT,
                        holdsCluster = true,
                    ),
                )
            "missing" -> assertThat(refusal).isEqualTo(Event.Setup.WorkspaceProfileMissing(localBinding.absolutePath, emptyList()))
            else -> assertThat(refusal).isInstanceOf(Event.Setup.ProfileFileUnreadable::class.java)
        }
        assertThat(workspaceFiles()).isEqualTo(before)
        verifyNoInteractions(vpcService)
    }

    /** Control: bind whatever the workspace holds; the bind then throws on the existing file. */
    @Test
    fun `a restore into a workspace bound to the restoring profile restores and leaves the binding as it is`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        stateManager.replace(ClusterState(name = "old-cluster", target = TestProfiles.awsTarget()))
        localState.bind(RESTORING_PROFILE)
        val before = localBinding.readBytes()

        service().restoreFromVpc("vpc-1").getOrThrow()

        assertThat(stateManager.load().name).isEqualTo("lab")
        assertThat(localBinding.readBytes()).isEqualTo(before)
        assertThat(emitted).noneMatch { it is Event.Setup.WorkspaceBound }
    }

    /**
     * A restore whose `state.json` save fails keeps the binding it wrote: a workspace's profile never
     * changes.
     *
     * Control: delete `state.local.json` after the failed save (`undoWrite`); it is then absent.
     */
    @Test
    fun `a restore whose state save fails keeps the binding`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        val failingSave = spy(stateManager)
        doThrow(IllegalStateException("disk full")).whenever(failingSave).replace(any())

        assertThatThrownBy { service(failingSave).restoreFromVpc("vpc-1").getOrThrow() }
            .hasMessageContaining("disk full")

        assertThat(localState.read()).isEqualTo(StoredProfileName.Found(RESTORING_PROFILE))
        assertThat(File(workspace, CLUSTER_STATE)).doesNotExist()
    }

    /**
     * The restore binds the workspace, so the target check that runs next in the same process passes.
     *
     * Control: skip the restore's `bind()`; the check then refuses a `state.json` with no binding.
     */
    @Test
    fun `a VPC restore that binds, then verify, passes in one run`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure))
        val check =
            WorkspaceTargetCheck(
                stateManager,
                profileStore,
                ProfileAccess(profileStore::load),
                eventBus,
                ProfileFileCheck(userDirectory),
                workspaceBinding,
            ) { restoring }

        service().restoreFromVpc("vpc-1").getOrThrow()

        assertThatCode { check.verify() }.doesNotThrowAnyException()
    }

    /** Control: `ignoreUnknownKeys = false` in the state format; the backup's `target.profile` then fails the read. */
    @Test
    fun `a backup with target profile restores and the saved file has no profile key`() {
        backupHolds(TestProfiles.awsTarget(infrastructure = infrastructure), backupProfile = "laptop")

        service().restoreFromVpc("vpc-1").getOrThrow()

        val saved = Json.parseToJsonElement(File(workspace, CLUSTER_STATE).readText()).jsonObject
        assertThat(saved.getValue("target").jsonObject).doesNotContainKey("profile")
    }

    /**
     * The refusal records whether the workspace is bound, which picks its remedy: a bound workspace
     * keeps its profile, so only an unbound one may be restored with another profile. A refused
     * restore leaves no `state.local.json`.
     *
     * Controls: record every workspace as bound (the unbound rows fail); `bind()` before the location
     * check (the unbound rows find a new `state.local.json`).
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
            localState.bind(RESTORING_PROFILE)
        }
        File(workspace, "notes.txt").writeText("the owner's notes")
        val before = workspaceFiles()

        val refused =
            assertThatThrownBy { service().restoreFromVpc("vpc-1").getOrThrow() }
                .isInstanceOf(CommandFailedException::class.java)
                .hasMessageContaining("aws eu-west-1")
                .hasMessageContaining("aws ${TestProfiles.REGION}")
                .hasMessageContaining("Restore it with a profile whose destination is at aws eu-west-1")
        // A bound workspace keeps its profile, so only a new workspace can take another one.
        if (bound) refused.hasMessageContaining("use a new workspace") else refused.hasMessageNotContaining("new workspace")

        assertThat(emitted.filterIsInstance<Event.Backup.RestoreLocationMismatch>()).containsExactly(
            Event.Backup.RestoreLocationMismatch(
                backupLocation = "aws eu-west-1",
                activeProfile = RESTORING_PROFILE,
                activeSource = ProfileSource.ENVIRONMENT,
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

        assertThatThrownBy { service().restoreFromVpc("vpc-1").getOrThrow() }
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

        assertThatThrownBy { service().restoreFromVpc("vpc-1").getOrThrow() }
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

        assertThatThrownBy { service().restoreFromVpc("vpc-1").getOrThrow() }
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
