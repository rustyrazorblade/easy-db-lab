package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.StartupInputs
import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.LegacyTargetRead
import com.rustyrazorblade.easydblab.configuration.aws.awsStateSerializers
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import kotlinx.serialization.SerializationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.File

/**
 * The check that a command runs with the profile and location its workspace was created with.
 *
 * It runs on a real state file and a real profile store, so the comparison is the one a command gets.
 * A refusal emits the mismatch event before it throws, because the executor prints nothing for a
 * [CommandFailedException]: the event is all the user sees. The workspace's profile is the real
 * `state.local.json` and the account default the real `default-profile`, both read at each check.
 */
class WorkspaceTargetCheckTest {
    @TempDir
    lateinit var workspace: File

    @TempDir
    lateinit var profileDir: File

    @TempDir
    lateinit var userDir: File

    private val stateFile by lazy { File(workspace, "state.json") }
    private val manager by lazy { ClusterStateManager(stateFile, awsStateFormat()) }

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

    private fun mismatches() = emitted.filterIsInstance<Event.Command.WorkspaceTargetMismatch>()

    private fun check(
        active: ActiveProfile = ActiveProfile.BUILT_IN,
        profileRegion: String = TestProfiles.REGION,
    ) = checkOver(TestProfiles.storeWith(profileDir, TestProfiles.profile(region = profileRegion)), active)

    /** A check over [store], reading the profile through it the way the Koin binding does. */
    private fun checkOver(
        store: ProfileStore,
        active: ActiveProfile,
        access: ProfileAccess = ProfileAccess(store::load),
        stateManager: ClusterStateManager = manager,
    ) = WorkspaceTargetCheck(
        stateManager,
        store,
        access,
        eventBus,
        ProfileFileCheck(workspace, userDir),
        WorkspaceLocalStateFile(workspace),
    ) { active }

    /** `init` recorded [name] as the workspace's profile. */
    private fun recordWorkspaceProfile(name: String = TestProfiles.DEFAULT_PROFILE_NAME) = WorkspaceLocalStateFile(workspace).write(name)

    @Test
    fun `a workspace with no state file passes`() {
        assertThatCode { check().verify() }.doesNotThrowAnyException()
    }

    @Test
    fun `a state that records no target fails at the check, before the command reads it`() {
        manager.replace(ClusterState(name = "c"))

        assertThatThrownBy { check().verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("state.json records no target")
            .hasMessageContaining("new workspace, or remove this one with 'clean'")
        assertThat(mismatches()).isEmpty()
    }

    /**
     * A literal `"target": null` is a recorded key, so the legacy read leaves it alone and the state
     * decodes with no target: the check refuses it and writes nothing.
     *
     * Control: make the legacy read treat a null target as missing; the load then fails with the
     * legacy read's "no target and no region" message, not "records no target".
     */
    @Test
    fun `a state whose target is a literal null fails at the check and is left as it was`() {
        val content = """{ "name": "c", "target": null }"""
        stateFile.writeText(content)
        val before = workspace.walkTopDown().map { it.relativeTo(workspace).path }.toList()

        assertThatThrownBy { check().verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("state.json records no target")
            .hasMessageContaining("new workspace, or remove this one with 'clean'")
        assertThat(mismatches()).isEmpty()
        assertThat(stateFile).hasContent(content)
        assertThat(workspace.walkTopDown().map { it.relativeTo(workspace).path }.toList()).isEqualTo(before)
    }

    @Test
    fun `the profile and location init recorded pass`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        recordWorkspaceProfile()

        assertThatCode { check().verify() }.doesNotThrowAnyException()
        assertThat(emitted).isEmpty()
    }

    /** Control: remove the name comparison; the check passes. */
    @Test
    fun `an environment profile that is not the workspace profile fails, naming both`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        recordWorkspaceProfile()

        assertThatThrownBy { check(active = ENV_LAB).verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("profile 'default'")
            .hasMessageContaining("active profile is 'lab'")
            .hasMessageContaining("EASY_DB_LAB_PROFILE=default")
        assertThat(mismatches()).containsExactly(
            Event.Command.WorkspaceTargetMismatch(
                workspaceProfile = TestProfiles.DEFAULT_PROFILE_NAME,
                workspaceLocation = "aws ${TestProfiles.REGION}",
                activeProfile = "lab",
                activeSource = ProfileSource.ENVIRONMENT,
            ),
        )
    }

    @Test
    fun `a profile whose destination moved to another region fails naming both regions`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget("eu-west-1")))
        recordWorkspaceProfile()

        assertThatThrownBy { check(profileRegion = "us-east-1").verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("eu-west-1")
            .hasMessageContaining("us-east-1")
            .hasMessageContaining("Run 'profile setup' to set the profile back")
            .hasMessageNotContaining("EASY_DB_LAB_PROFILE=")
        assertThat(mismatches()).containsExactly(
            Event.Command.WorkspaceTargetMismatch(
                workspaceProfile = TestProfiles.DEFAULT_PROFILE_NAME,
                workspaceLocation = "aws eu-west-1",
                activeProfile = TestProfiles.DEFAULT_PROFILE_NAME,
                activeSource = ProfileSource.BUILT_IN,
                activeLocation = "aws us-east-1",
            ),
        )
    }

    /**
     * The location comes from the bound [ProfileAccess], the reader `init` builds the target from, so
     * the two cannot disagree when the file on disk says something else.
     *
     * Control: build the access from the store inside the check; it reads eu-west-1 from the file
     * and the check fails.
     */
    @Test
    fun `the location is read through the bound profile access, not the file`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        recordWorkspaceProfile()
        val store = TestProfiles.storeWith(profileDir, TestProfiles.profile(region = "eu-west-1"))
        val access = TestProfiles.accessOf(TestProfiles.profile())

        assertThatCode {
            checkOver(store, ActiveProfile.BUILT_IN, access).verify()
        }.doesNotThrowAnyException()
        assertThat(mismatches()).isEmpty()
    }

    /**
     * A profile with a blank region (an edited or converted file; setup never saves one) has no
     * destination to compare: the check names the missing region and setup, not a mismatch with an
     * empty location.
     *
     * Control: drop the blank-region check; the mismatch message "is at aws " is thrown instead.
     */
    @Test
    fun `a profile with a blank region fails naming the missing region and setup`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        recordWorkspaceProfile()

        assertThatThrownBy { check(profileRegion = "").verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("records no region")
            .hasMessageContaining("profile setup")
        assertThat(mismatches()).isEmpty()
    }

    /**
     * A state whose location has a blank region fails whether or not the profile is set up, so every
     * region read after the check, such as the kit store's signing region, has one.
     *
     * Control: remove the state-region check; the check over the unset profile then passes.
     */
    @Test
    fun `a state whose location has a blank region fails, before profile setup too`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget("")))

        listOf(check(), checkOver(TestProfiles.store(File(profileDir, "unset")), ActiveProfile.BUILT_IN)).forEach {
            assertThatThrownBy { it.verify() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("state.json records a location with no region")
                .hasMessageContaining("new workspace, or remove this one with 'clean'")
        }
        assertThat(mismatches()).isEmpty()
    }

    @Test
    fun `before profile setup only the profile name is compared, so a display command still runs`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget("eu-west-1")))
        recordWorkspaceProfile()
        val unset = { active: ActiveProfile -> checkOver(TestProfiles.store(profileDir), active) }

        assertThatCode { unset(ActiveProfile.BUILT_IN).verify() }.doesNotThrowAnyException()
        assertThatThrownBy { unset(ENV_LAB).verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("EASY_DB_LAB_PROFILE=default")
    }

    /**
     * A profile file that does not parse counts as set up but gives no location, so the check fails
     * closed, naming the file, the reason and the remedy, rather than skip the comparison. Another
     * profile's name still fails as a mismatch first.
     *
     * Control: return null from the check's profile load on a
     * [com.rustyrazorblade.easydblab.configuration.profile.ProfileFileException]; the first
     * assertion then fails, because the check passes.
     */
    @Test
    fun `a profile file that does not parse fails the check naming the file`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        val profileFile = File(profileDir, Constants.ConfigPaths.PROFILE_FILE)
        profileFile.writeText("destination: [")
        recordWorkspaceProfile()
        val broken = { active: ActiveProfile -> checkOver(TestProfiles.store(profileDir), active) }

        assertThatThrownBy { broken(ActiveProfile.BUILT_IN).verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("The active profile 'default' cannot be read")
            .hasMessageContaining(profileFile.absolutePath)
            .hasMessageContaining("Fix the file")
        assertThat(emitted).isEmpty()
        assertThatThrownBy { broken(ENV_LAB).verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("EASY_DB_LAB_PROFILE=default")
    }

    @Test
    fun `a state whose location type no target registers fails naming the type and the way out`() {
        stateFile.writeText("""{ "name": "c", "target": { "location": { "type": "mars" } } }""")

        assertThatThrownBy { check().verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasCauseInstanceOf(SerializationException::class.java)
            .hasMessageContaining("this version does not know target type 'mars'. Known types: aws")
            .hasMessageContaining("new workspace, or remove this one with 'clean'")
    }

    /**
     * Malformed JSON escapes `load()` as the same [SerializationException] an unregistered type
     * does, so it gets the same way out.
     */
    @Test
    fun `a state that is not JSON fails naming the file and the way out`() {
        stateFile.writeText("{ not json")

        assertThatThrownBy { check().verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasCauseInstanceOf(SerializationException::class.java)
            .hasMessageContaining(stateFile.absolutePath)
            .hasMessageContaining("new workspace, or remove this one with 'clean'")
    }

    /**
     * A pre-4b state with no region fails in the real legacy read, which names only the missing
     * fields; the check gives the one way out.
     *
     * Control: drop `REMEDY` from the check's decode failure; the message then has no way out.
     */
    @Test
    fun `a legacy state with no region fails naming the missing region and the way out`() {
        stateFile.writeText("""{ "name": "legacy" }""")
        val legacyManager = ClusterStateManager(stateFile, ClusterStateFormat(awsStateSerializers, LegacyTargetRead()))
        val store = TestProfiles.storeWith(profileDir, TestProfiles.profile())
        val legacyCheck = checkOver(store, ActiveProfile.BUILT_IN, stateManager = legacyManager)

        assertThatThrownBy { legacyCheck.verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("no initConfig.region")
            .hasMessageContaining("new workspace, or remove this one with 'clean'")
    }

    /**
     * A workspace with a `state.json` is bound to the profile it was set up with, so a missing
     * `state.local.json` fails for every active profile, set up or not, before any setup could start.
     * The remedy is only to restore the file with that profile: never to delete it, never `clean`.
     *
     * Control: read a missing file as "no profile" again; every row passes.
     */
    @ParameterizedTest(name = "{0} from {1}, set up {2}")
    @CsvSource("default,BUILT_IN,true", "lab,ENVIRONMENT,true", "lab,ENVIRONMENT,false", "default,ACCOUNT_DEFAULT,false")
    fun `a workspace with a state json and no state local json fails, naming the file and its restore`(
        name: String,
        source: ProfileSource,
        setUp: Boolean,
    ) {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        val store = if (setUp) TestProfiles.storeWith(profileDir, TestProfiles.profile()) else TestProfiles.store(File(profileDir, "unset"))
        val local = File(workspace, Constants.Workspace.LOCAL_STATE_FILE)

        assertThatThrownBy { checkOver(store, ActiveProfile(name, source)).verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining(local.absolutePath)
            .hasMessageContaining("It must hold {\"profile\": \"<name>\"}, naming the profile this workspace was set up with")
            .hasMessageContaining("A workspace's profile never changes.")
            .hasMessageNotContaining("delete")
            .hasMessageNotContaining("'clean'")
        assertThat(emitted).containsExactly(Event.Setup.WorkspaceProfileMissing(local.absolutePath))
        assertThat(local).doesNotExist()
    }

    /**
     * A `state.local.json` that cannot be read fails, naming the file and its form, never `clean`,
     * which would delete the `state.json` of a live cluster. The `../x` row names a bad profile.
     *
     * Control: skip the workspace file read (both rows pass); read a bad name as absent (the `../x`
     * row passes).
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["{ not json", """{"profile":"../x"}"""])
    fun `an unreadable state local json fails, naming the file and its form`(text: String) {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        val local = File(workspace, Constants.Workspace.LOCAL_STATE_FILE).apply { writeText(text) }

        assertThatThrownBy { check().verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining(local.absolutePath)
            .hasMessageContaining("It must hold {\"profile\": \"<name>\"}")
            .hasMessageNotContaining("'clean'")
            .hasMessageNotContaining("delete")
        assertThat(emitted.filterIsInstance<Event.Setup.ProfileFileUnreadable>().map { it.source })
            .containsExactly(ProfileSource.WORKSPACE)
    }

    /**
     * With no `state.json` there is no cluster to protect, so a broken `state.local.json` does not
     * stop the command: step 2 comes before step 3.
     *
     * Control: read `state.local.json` before the `state.json` existence check; the check refuses.
     */
    @Test
    fun `a broken state local json with no state json passes`() {
        File(workspace, Constants.Workspace.LOCAL_STATE_FILE).writeText("{ not json")

        assertThatCode { check().verify() }.doesNotThrowAnyException()
        assertThat(emitted).isEmpty()
    }

    /**
     * A broken `default-profile` matters only when the profile fell through to it: with the profile
     * from `EASY_DB_LAB_PROFILE` the check passes.
     *
     * Control: refuse every unreadable `default-profile` whatever the source; the check refuses.
     */
    @Test
    fun `a broken default-profile with the profile from the environment passes`() {
        File(userDir, Constants.ConfigPaths.DEFAULT_PROFILE_FILE).writeText("../outside\n")

        assertThatCode { check(active = ENV_LAB).verify() }.doesNotThrowAnyException()
        assertThat(emitted).isEmpty()
    }

    /** Control: check `default-profile` after the `state.json` existence check; the check passes. */
    @Test
    fun `an unreadable default-profile fails with no state json, naming profile use`() {
        File(userDir, Constants.ConfigPaths.DEFAULT_PROFILE_FILE).writeText("../outside\n")

        assertThatThrownBy { check().verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("default-profile")
            .hasMessageContaining("Run 'easy-db-lab profile use <name>' to rewrite it.")
    }

    /**
     * The process started over a broken `state.local.json`, so the profile resolved past it; a hand
     * fix in the same process (the REPL) is seen by the next check.
     *
     * Control: cache the workspace file's read in the check's constructor; the check refuses the file.
     */
    @Test
    fun `a state local json that is broken at start and repaired in the same process passes verify`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        File(workspace, Constants.Workspace.LOCAL_STATE_FILE).writeText("{ not json")
        val active = startupProfile()

        recordWorkspaceProfile(active.name)

        assertThatCode { check(active = active).verify() }.doesNotThrowAnyException()
    }

    /** Control: cache the `default-profile` read in the check's constructor; the check refuses the file. */
    @Test
    fun `a default-profile that is broken at start and repaired by profile use in the same process passes verify`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        recordWorkspaceProfile()
        File(userDir, Constants.ConfigPaths.DEFAULT_PROFILE_FILE).writeText("../outside\n")
        val active = startupProfile()

        AccountDefaultProfile(userDir).write(TestProfiles.DEFAULT_PROFILE_NAME)

        assertThatCode { check(active = active).verify() }.doesNotThrowAnyException()
    }

    /** The profile `Main` resolves over this workspace and user directory, with no environment variable. */
    private fun startupProfile(): ActiveProfile {
        val inputs = StartupInputs(ProcessEnvironment(mapOf(Constants.Environment.USER_DIR to userDir.absolutePath)), workspace, userDir)
        val resolved = StartupProfile.resolve(null, inputs)
        val ready = resolved as? StartupProfile.Ready ?: error("the profile did not resolve: $resolved")
        return ready.profile
    }

    private companion object {
        /** A profile named by `EASY_DB_LAB_PROFILE`, not the workspace's. */
        val ENV_LAB = ActiveProfile("lab", ProfileSource.ENVIRONMENT)
    }
}
