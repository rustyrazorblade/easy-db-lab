package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.common.ProfileSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Named
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * The texts of the workspace binding: what a refusal says repairs it, beside a `state.json` and in a
 * directory with none.
 *
 * Strategy: the invariant is the remedy. Beside a `state.json` the only repair is the binding
 * restored with the original name, so every such refusal names `{"profile":`, `state.local.json` and
 * the saved names, and never `down`, `clean`, delete or `profile use`. With no `state.json`, `clean`
 * unbinds the directory. One table holds every refusal by both cases; the `holdsCluster` texts of
 * `WorkspaceBindingRefused`, `InitError` and `WorkspaceBound` are one small table each.
 */
class WorkspaceBindingEventsTest {
    /**
     * Controls: drop the saved-names line from the restore remedy (every row fails on `lab`); give an
     * unreadable binding the restore remedy with no `state.json` (its row fails on `clean`).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("besideCluster")
    fun `beside a state json a refusal says only to restore the binding with the original name`(text: String) {
        assertThat(text)
            .contains("{\"profile\":", "state.local.json", "Saved profiles: lab, ops.")
            .doesNotContain("down", "clean", "delete", "profile use")
    }

    @Test
    fun `an unreadable binding with no state json says clean unbinds the directory`() {
        val text =
            Event.Setup
                .ProfileFileUnreadable(ProfileSource.WORKSPACE, "/ws/state.local.json", "it is not JSON", holdsCluster = false)
                .toDisplayString()

        assertThat(text)
            .contains("/ws/state.local.json cannot be read: it is not JSON", "run 'easy-db-lab clean' here to unbind it")
            .doesNotContain("{\"profile\":")
    }

    @Test
    fun `an unreadable default-profile says profile use --global`() {
        val text =
            Event.Setup
                .ProfileFileUnreadable(ProfileSource.ACCOUNT_DEFAULT, "/u/default-profile", "bad name")
                .toDisplayString()

        assertThat(text).contains("Run 'easy-db-lab profile use --global <name>' to rewrite it.")
    }

    /** Control: drop `holdsCluster` from the text (one row fails). */
    @ParameterizedTest(name = "holds a cluster: {0}")
    @ValueSource(booleans = [true, false])
    fun `a refused binding names both profiles and offers clean only with no state json`(holdsCluster: Boolean) {
        val text =
            Event.Setup
                .WorkspaceBindingRefused("/ws", "lab", "ops", ProfileSource.ENVIRONMENT, holdsCluster)
                .toDisplayString()

        assertThat(text)
            .contains("/ws is bound to profile 'lab', but the profile asked for is 'ops' (from EASY_DB_LAB_PROFILE)")
            .contains("A workspace's profile never changes.", "new workspace for profile 'ops'.")
        if (holdsCluster) assertThat(text).doesNotContain("clean") else assertThat(text).contains("run 'easy-db-lab clean' here")
    }

    /**
     * The refusal says how to reach the bound profile as the source allows: only the variable
     * outranks a binding read at startup, so any other source means the binding was written after
     * the process started; `profile use` (no source) and `--name` add nothing.
     *
     * Control: drop the source's sentence (the ENVIRONMENT and restart rows fail).
     */
    @ParameterizedTest(name = "source {0}")
    @CsvSource(
        "ENVIRONMENT, variable",
        "WORKSPACE, restart",
        "ACCOUNT_DEFAULT, restart",
        "BUILT_IN, restart",
        "COMMAND_OPTION, nothing",
        "none, nothing",
    )
    fun `a refused binding says how to reach the bound profile as the source allows`(
        source: String,
        remedy: String,
    ) {
        val text =
            Event.Setup
                .WorkspaceBindingRefused("/ws", "lab", "ops", ProfileSource.entries.firstOrNull { it.name == source }, true)
                .toDisplayString()

        val variable = "Unset EASY_DB_LAB_PROFILE, or set it to 'lab', to use this workspace."
        val restart = "The binding was written after easy-db-lab started: start it again to use this workspace."
        when (remedy) {
            "variable" -> assertThat(text).contains(variable).doesNotContain(restart)
            "restart" -> assertThat(text).contains(restart).doesNotContain(variable)
            else -> assertThat(text).doesNotContain(variable, restart)
        }
    }

    /** Control: always print the `clean` remedy (the no-`state.json` row fails). */
    @ParameterizedTest(name = "holds a cluster: {0}")
    @ValueSource(booleans = [true, false])
    fun `init over existing files offers clean only beside a state json`(holdsCluster: Boolean) {
        val text = Event.Setup.InitError(listOf("sshConfig"), holdsCluster).toDisplayString()

        assertThat(text).contains("  - sshConfig")
        if (holdsCluster) {
            assertThat(text).contains("--clean").doesNotContain("does not delete")
        } else {
            assertThat(text).contains("does not delete these files: move them, or use a new directory.").doesNotContain("--clean")
        }
    }

    /** Control: print the `--global` sentence for every source (the source row fails). */
    @Test
    fun `a binding by profile use says how to make the profile the account default`() {
        val byUse = Event.Setup.WorkspaceBound("/ws", "lab").toDisplayString()
        val byInit = Event.Setup.WorkspaceBound("/ws", "lab", ProfileSource.ENVIRONMENT).toDisplayString()

        assertThat(byUse).contains("Bound /ws to profile 'lab'", "profile use --global lab")
        assertThat(byInit).contains("(from EASY_DB_LAB_PROFILE)", "only 'clean' unbinds it").doesNotContain("--global")
    }

    companion object {
        private val SAVED = listOf("lab", "ops")

        @JvmStatic
        fun besideCluster(): List<Arguments> =
            listOf(
                Arguments.of(
                    Named.of("missing binding", Event.Setup.WorkspaceProfileMissing("/ws/state.local.json", SAVED).toDisplayString()),
                ),
                Arguments.of(
                    Named.of(
                        "unreadable binding",
                        Event.Setup
                            .ProfileFileUnreadable(ProfileSource.WORKSPACE, "/ws/state.local.json", "it is not JSON", true, SAVED)
                            .toDisplayString(),
                    ),
                ),
            )
    }
}
