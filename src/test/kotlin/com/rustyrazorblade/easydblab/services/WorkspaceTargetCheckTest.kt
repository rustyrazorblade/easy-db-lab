package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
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
import java.io.File

/**
 * The check that a command runs with the profile and location its workspace was created with.
 *
 * It runs on a real state file and a real profile store, so the comparison is the one a command gets.
 * A refusal emits the mismatch event before it throws, because the executor prints nothing for a
 * [CommandFailedException]: the event is all the user sees.
 */
class WorkspaceTargetCheckTest {
    @TempDir
    lateinit var workspace: File

    @TempDir
    lateinit var profileDir: File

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
        active: String = TestProfiles.DEFAULT_PROFILE_NAME,
        profileRegion: String = TestProfiles.REGION,
    ) = WorkspaceTargetCheck(
        manager,
        TestProfiles.storeWith(profileDir, TestProfiles.profile(region = profileRegion)),
        eventBus,
    ) { active }

    @Test
    fun `a workspace with no state file passes`() {
        assertThatCode { check().check() }.doesNotThrowAnyException()
    }

    @Test
    fun `a state that records no target fails at the check, before the command reads it`() {
        manager.replace(ClusterState(name = "c"))

        assertThatThrownBy { check().check() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("state.json records no target")
            .hasMessageContaining("new workspace")
        assertThat(mismatches()).isEmpty()
    }

    @Test
    fun `the profile and location init recorded pass`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))

        assertThatCode { check().check() }.doesNotThrowAnyException()
        assertThat(emitted).isEmpty()
    }

    @Test
    fun `another active profile fails naming both profiles`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))

        assertThatThrownBy { check(active = "lab").check() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("profile 'default'")
            .hasMessageContaining("active profile is 'lab'")
            .hasMessageContaining("EASY_DB_LAB_PROFILE=default")
        assertThat(mismatches()).containsExactly(
            Event.Command.WorkspaceTargetMismatch(
                workspaceProfile = TestProfiles.DEFAULT_PROFILE_NAME,
                workspaceLocation = "aws ${TestProfiles.REGION}",
                activeProfile = "lab",
            ),
        )
    }

    @Test
    fun `a profile whose destination moved to another region fails naming both regions`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget("eu-west-1")))

        assertThatThrownBy { check(profileRegion = "us-east-1").check() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("eu-west-1")
            .hasMessageContaining("us-east-1")
            .hasMessageContaining("Set the profile back")
            .hasMessageNotContaining("EASY_DB_LAB_PROFILE")
        assertThat(mismatches()).containsExactly(
            Event.Command.WorkspaceTargetMismatch(
                workspaceProfile = TestProfiles.DEFAULT_PROFILE_NAME,
                workspaceLocation = "aws eu-west-1",
                activeProfile = TestProfiles.DEFAULT_PROFILE_NAME,
                activeLocation = "aws us-east-1",
            ),
        )
    }

    @Test
    fun `before profile setup only the profile name is compared, so a display command still runs`() {
        manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget("eu-west-1")))
        val unset = { active: String -> WorkspaceTargetCheck(manager, TestProfiles.store(profileDir), eventBus) { active } }

        assertThatCode { unset(TestProfiles.DEFAULT_PROFILE_NAME).check() }.doesNotThrowAnyException()
        assertThatThrownBy { unset("lab").check() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("EASY_DB_LAB_PROFILE=default")
    }

    @Test
    fun `a state whose location type no target registers fails naming the type and the way out`() {
        stateFile.writeText("""{ "name": "c", "target": { "profile": "default", "location": { "type": "mars" } } }""")

        assertThatThrownBy { check().check() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasCauseInstanceOf(SerializationException::class.java)
            .hasMessageContaining("unknown location type 'mars'")
            .hasMessageContaining("new workspace, or remove this one with 'clean'")
    }
}
