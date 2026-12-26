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

    /** Holds one saved profile, `lab`, which a refusal beside a `state.json` lists. */
    @TempDir
    lateinit var profilesDir: File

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
        ProfileFileCheck(userDir),
        WorkspaceBinding(eventBus, WorkspaceLocalStateFile(workspace), stateManager, TestProfiles.saved(profilesDir)),
    ) { active }

    /** `init` bound the workspace to [name]. */
    private fun recordWorkspaceProfile(name: String = TestProfiles.DEFAULT_PROFILE_NAME) = WorkspaceLocalStateFile(workspace).bind(name)

    @Test
    fun `a workspace with no state file passes`() {
        assertThatCode { check().verify() }.doesNotThrowAnyException()
    }

    @Test
    fun `a state that records no target fails at the check, before the command reads it`() {
        manager.replace(ClusterState(name = "c"))
        recordWorkspaceProfile()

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
        recordWorkspaceProfile()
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
        recordWorkspaceProfile()

        listOf(check(), checkOver(TestProfiles.store(File(profileDir, "unset")), ActiveProfile.BUILT_IN)).forEach {
            assertThatThrownBy { it.verify() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("state.json records a location with no region")
                .hasMessageContaining("new workspace, or remove this one with 'clean'")
        }
        assertThat(mismatches()).isEmpty()
    }

    @Test
    fun `before profile setup only the binding is checked, so a display command still runs`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget("eu-west-1")))
        recordWorkspaceProfile()
        val unset = { active: ActiveProfile -> checkOver(TestProfiles.store(profileDir), active) }

        assertThatCode { unset(ActiveProfile.BUILT_IN).verify() }.doesNotThrowAnyException()
        assertThatThrownBy { unset(ENV_LAB).verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("is bound to profile 'default', but the profile asked for is 'lab'")
    }

    /**
     * A profile file that does not parse counts as set up but gives no location, so the check fails
     * closed, naming the file, the reason and the remedy, rather than skip the comparison. Another
     * profile than the binding's still fails as a refused binding first.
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
            .hasMessageContaining("is bound to profile 'default'")
    }

    @Test
    fun `a state whose location type no target registers fails naming the type and the way out`() {
        stateFile.writeText("""{ "name": "c", "target": { "location": { "type": "mars" } } }""")
        recordWorkspaceProfile()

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
        recordWorkspaceProfile()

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
        recordWorkspaceProfile()
        val legacyManager = ClusterStateManager(stateFile, ClusterStateFormat(awsStateSerializers, LegacyTargetRead()))
        val store = TestProfiles.storeWith(profileDir, TestProfiles.profile())
        val legacyCheck = checkOver(store, ActiveProfile.BUILT_IN, stateManager = legacyManager)

        assertThatThrownBy { legacyCheck.verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("no initConfig.region")
            .hasMessageContaining("new workspace, or remove this one with 'clean'")
    }

    /**
     * The binding is checked in every directory, before the `state.json` early return: beside a
     * `state.json` a missing or unreadable binding refuses with the restore remedy and the saved
     * names; with none, a binding to another profile or one that cannot be read still refuses.
     *
     * Control: return early with no `state.json` before the binding is checked (the no-`state.json`
     * refusal rows pass).
     */
    @ParameterizedTest(name = "state.json {0}, binding {1}, active {2}")
    @CsvSource(
        "true, other, lab, WorkspaceBindingRefused",
        "true, missing, default, WorkspaceProfileMissing",
        "true, unreadable, default, ProfileFileUnreadable",
        "true, bound, default, pass",
        "false, other, lab, WorkspaceBindingRefused",
        "false, unreadable, default, ProfileFileUnreadable",
        "false, bound, default, pass",
        "false, missing, lab, pass",
    )
    fun `the binding refuses another profile, a missing one beside a state json and an unreadable one`(
        holdsCluster: Boolean,
        binding: String,
        activeName: String,
        expected: String,
    ) {
        TestProfiles.storeWith(File(profilesDir, "lab"))
        if (holdsCluster) manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        val local = File(workspace, Constants.Workspace.LOCAL_STATE_FILE)
        when (binding) {
            "other", "bound" -> recordWorkspaceProfile()
            "unreadable" -> local.writeText("{ not json")
        }
        val active = ActiveProfile(activeName, if (activeName == "lab") ProfileSource.ENVIRONMENT else ProfileSource.WORKSPACE)
        val verify = { check(active = active).verify() }

        if (expected == "pass") {
            assertThatCode { verify() }.doesNotThrowAnyException()
            assertThat(emitted).isEmpty()
            return
        }
        assertThatThrownBy { verify() }.isInstanceOf(CommandFailedException::class.java)
        val refusal = emitted.single()
        assertThat(refusal::class.simpleName).isEqualTo(expected)
        when (refusal) {
            is Event.Setup.WorkspaceBindingRefused ->
                assertThat(refusal).isEqualTo(
                    Event.Setup.WorkspaceBindingRefused(workspace.absolutePath, "default", "lab", ProfileSource.ENVIRONMENT, holdsCluster),
                )
            is Event.Setup.WorkspaceProfileMissing ->
                assertThat(refusal).isEqualTo(Event.Setup.WorkspaceProfileMissing(local.absolutePath, listOf("lab")))
            is Event.Setup.ProfileFileUnreadable ->
                assertThat(refusal.holdsCluster to refusal.saved)
                    .isEqualTo(holdsCluster to if (holdsCluster) listOf("lab") else emptyList())
            else -> error("unexpected refusal $refusal")
        }
        assertThat(local.exists()).isEqualTo(binding != "missing")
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
    fun `an unreadable default-profile fails with no state json, naming profile use --global`() {
        File(userDir, Constants.ConfigPaths.DEFAULT_PROFILE_FILE).writeText("../outside\n")

        assertThatThrownBy { check().verify() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("default-profile")
            .hasMessageContaining("Run 'easy-db-lab profile use --global <name>' to rewrite it.")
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
        val local = File(workspace, Constants.Workspace.LOCAL_STATE_FILE).apply { writeText("{ not json") }
        val active = startupProfile()

        local.writeText("{\"profile\":\"${active.name}\"}\n")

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
