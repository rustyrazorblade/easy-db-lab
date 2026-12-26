package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java.io.File

/**
 * The one owner of the binding rule, over a real `state.local.json`, a real `state.json` and a
 * capturing event bus.
 *
 * Strategy: the input space is the binding (none, the profile, another profile, unreadable) by
 * whether a `state.json` is there. One table pins what [WorkspaceBinding.state] reads for each, and
 * one pins what [WorkspaceBinding.bind] does for each: it writes only in an unbound directory with no
 * cluster, and every other case either passes untouched or refuses with nothing written.
 */
class WorkspaceBindingTest {
    @TempDir
    lateinit var workspace: File

    @TempDir
    lateinit var profilesDir: File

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

    private val local by lazy { File(workspace, Constants.Workspace.LOCAL_STATE_FILE) }
    private val manager by lazy { ClusterStateManager(File(workspace, "state.json"), awsStateFormat()) }
    private val binding by lazy {
        WorkspaceBinding(eventBus, WorkspaceLocalStateFile(workspace), manager, TestProfiles.saved(profilesDir))
    }

    private fun arrange(
        file: String,
        holdsCluster: Boolean,
    ) {
        TestProfiles.storeWith(File(profilesDir, "lab"))
        if (holdsCluster) manager.replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
        when (file) {
            "lab" -> WorkspaceLocalStateFile(workspace).bind("lab")
            "other" -> WorkspaceLocalStateFile(workspace).bind("other")
            "unreadable" -> local.writeText("{ not json")
        }
    }

    /** Control: drop the saved names from an unreadable binding beside a cluster (its row fails). */
    @ParameterizedTest(name = "binding {0}, state.json {1}")
    @CsvSource(
        "none, false",
        "none, true",
        "lab, false",
        "lab, true",
        "unreadable, false",
        "unreadable, true",
    )
    fun `state reads the binding once with whether the directory holds a cluster`(
        file: String,
        holdsCluster: Boolean,
    ) {
        arrange(file, holdsCluster)

        val state = binding.state()

        assertThat(state.holdsCluster).isEqualTo(holdsCluster)
        when (val read = state.binding) {
            Binding.Unbound -> assertThat(file).isEqualTo("none")
            is Binding.Bound -> assertThat(read.name).isEqualTo(file)
            is Binding.Unreadable -> {
                assertThat(file).isEqualTo("unreadable")
                assertThat(read.problem.source).isEqualTo(ProfileSource.WORKSPACE)
                assertThat(read.problem.holdsCluster).isEqualTo(holdsCluster)
                assertThat(read.problem.saved).isEqualTo(if (holdsCluster) listOf("lab") else emptyList())
            }
        }
    }

    @Test
    fun `bind in an empty directory writes the binding and emits one WorkspaceBound`() {
        assertThat(binding.bind("lab", ProfileSource.ENVIRONMENT)).isTrue()

        assertThat(WorkspaceLocalStateFile(workspace).read()).isEqualTo(StoredProfileName.Found("lab"))
        assertThat(emitted).containsExactly(Event.Setup.WorkspaceBound(workspace.absolutePath, "lab", ProfileSource.ENVIRONMENT))
    }

    /**
     * Every case but the empty directory writes nothing: the same profile passes silently, and the
     * rest refuse with their event.
     *
     * Controls: when the state is not `Unbound`, return false without `requireBoundTo` (the `other`
     * rows emit no refusal and fail); ignore `holdsCluster` (the `none, true` row binds and fails).
     */
    @ParameterizedTest(name = "binding {0}, state.json {1}")
    @CsvSource(
        "lab, false, pass",
        "lab, true, pass",
        "other, false, WorkspaceBindingRefused",
        "other, true, WorkspaceBindingRefused",
        "unreadable, false, ProfileFileUnreadable",
        "unreadable, true, ProfileFileUnreadable",
        "none, true, WorkspaceProfileMissing",
    )
    fun `bind writes nothing unless the directory is unbound and holds no cluster`(
        file: String,
        holdsCluster: Boolean,
        expected: String,
    ) {
        arrange(file, holdsCluster)
        val before = local.takeIf { it.exists() }?.readBytes()

        if (expected == "pass") {
            assertThat(binding.bind("lab", null)).isFalse()
            assertThat(emitted).isEmpty()
        } else {
            assertThatThrownBy { binding.bind("lab", null) }.isInstanceOf(CommandFailedException::class.java)
            assertThat(emitted.map { it::class.simpleName }).containsExactly(expected)
        }
        assertThat(local.takeIf { it.exists() }?.readBytes()).isEqualTo(before)
    }

    /**
     * Another process binds the directory after [WorkspaceBinding.bind] read it as unbound and before
     * it writes. The bind then judges the binding that won, as if it had read it first: the same
     * profile passes, another profile is refused, and the winner's file is kept.
     *
     * Control: let the `FileAlreadyExistsException` from the write escape (both rows fail).
     */
    @ParameterizedTest(name = "another process binds {0}")
    @CsvSource(
        "lab, pass",
        "other, WorkspaceBindingRefused",
    )
    fun `bind judges a binding another process wrote after the read`(
        raced: String,
        expected: String,
    ) {
        TestProfiles.storeWith(File(profilesDir, "lab"))
        // The first read sees no file, and the other process writes its binding right after it.
        val racing = spy(WorkspaceLocalStateFile(workspace))
        var firstRead = true
        doAnswer { read ->
            if (firstRead) {
                firstRead = false
                WorkspaceLocalStateFile(workspace).bind(raced)
                StoredProfileName.Absent
            } else {
                read.callRealMethod()
            }
        }.whenever(racing).read()
        val racedBinding = WorkspaceBinding(eventBus, racing, manager, TestProfiles.saved(profilesDir))

        if (expected == "pass") {
            assertThat(racedBinding.bind("lab", null)).isFalse()
            assertThat(emitted).isEmpty()
        } else {
            assertThatThrownBy { racedBinding.bind("lab", null) }.isInstanceOf(CommandFailedException::class.java)
            assertThat(emitted.map { it::class.simpleName }).containsExactly(expected)
        }
        assertThat(WorkspaceLocalStateFile(workspace).read()).isEqualTo(StoredProfileName.Found(raced))
    }
}
