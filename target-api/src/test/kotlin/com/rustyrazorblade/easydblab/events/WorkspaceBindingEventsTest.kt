package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.common.ProfileSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * The texts of the workspace binding: what each refusal says repairs it.
 *
 * Strategy: the invariant is the remedy, so one table holds every binding text with what it must
 * and must not say. Beside a `state.json` the only repair is the binding restored with the original
 * name: such a refusal names `{"profile":`, `state.local.json` and the saved names, and never
 * `down`, `clean`, delete or `profile use`. With no `state.json`, `clean` unbinds the directory.
 * Only `EASY_DB_LAB_PROFILE` outranks a binding, so only that source gets a sentence about it.
 *
 * Controls: drop the saved-names line from the restore remedy (both `beside a cluster` rows fail);
 * give an unreadable binding the restore remedy with no `state.json` (its row fails); drop
 * `holdsCluster` from the refusal text (a `refused` row fails); drop the variable sentence (the
 * `refused, from the variable` rows fail); always print `--clean` in `InitError` (its no-cluster row
 * fails); drop the stays-bound line from `InitError` (both `init` rows fail); print the `--global`
 * sentence for every source (the `bound by init` row fails).
 */
class WorkspaceBindingEventsTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("texts")
    fun `each binding text names its remedy and nothing else`(
        text: String,
        says: List<String>,
        neverSays: List<String>,
    ) {
        assertThat(text).contains(says)
        neverSays.forEach { assertThat(text).doesNotContain(it) }
    }

    companion object {
        private val SAVED = listOf("lab", "ops")
        private val RESTORE = listOf("{\"profile\":", "state.local.json", "Saved profiles: lab, ops.")
        private val ONLY_RESTORE = listOf("down", "clean", "delete", "profile use")
        private const val VARIABLE = "Unset EASY_DB_LAB_PROFILE, or set it to 'lab', to use this workspace."
        private const val NAMES = "/ws is bound to profile 'lab', but the profile asked for is 'ops'"

        private fun row(
            name: String,
            event: Event,
            says: List<String>,
            neverSays: List<String> = emptyList(),
        ): Arguments = Arguments.of(Named.of(name, event.toDisplayString()), says, neverSays)

        private fun refused(
            source: ProfileSource?,
            holdsCluster: Boolean,
        ) = Event.Setup.WorkspaceBindingRefused("/ws", "lab", "ops", source, holdsCluster)

        @JvmStatic
        fun texts(): List<Arguments> = fileProblems() + refusals() + bindings()

        private fun fileProblems(): List<Arguments> =
            listOf(
                row(
                    "missing binding beside a cluster",
                    Event.Setup.WorkspaceProfileMissing("/ws/state.local.json", SAVED),
                    RESTORE,
                    ONLY_RESTORE,
                ),
                row(
                    "unreadable binding beside a cluster",
                    Event.Setup.ProfileFileUnreadable(ProfileSource.WORKSPACE, "/ws/state.local.json", "it is not JSON", true, SAVED),
                    RESTORE,
                    ONLY_RESTORE,
                ),
                row(
                    "unreadable binding, no cluster",
                    Event.Setup.ProfileFileUnreadable(
                        ProfileSource.WORKSPACE,
                        "/ws/state.local.json",
                        "it is not JSON",
                        false,
                        emptyList(),
                    ),
                    listOf("/ws/state.local.json cannot be read: it is not JSON", "run 'easy-db-lab clean' here to unbind it"),
                    listOf("{\"profile\":"),
                ),
                row(
                    "unreadable default-profile",
                    Event.Setup.ProfileFileUnreadable(ProfileSource.ACCOUNT_DEFAULT, "/u/default-profile", "bad name", false, emptyList()),
                    listOf("Run 'easy-db-lab profile use --global <name>' to rewrite it."),
                ),
            )

        private fun refusals(): List<Arguments> =
            listOf(
                row(
                    "refused, from the variable, beside a cluster",
                    refused(ProfileSource.ENVIRONMENT, true),
                    listOf(
                        "$NAMES (from EASY_DB_LAB_PROFILE)",
                        "A workspace's profile never changes.",
                        VARIABLE,
                        "Use a new workspace for profile 'ops'.",
                    ),
                    listOf("clean"),
                ),
                row(
                    "refused, from the variable, no cluster",
                    refused(ProfileSource.ENVIRONMENT, false),
                    listOf(VARIABLE, "run 'easy-db-lab clean' here to unbind it. Otherwise, use a new workspace for profile 'ops'."),
                ),
                row("refused, built-in", refused(ProfileSource.BUILT_IN, true), listOf(NAMES), listOf(VARIABLE, "start it again")),
                row("refused by profile use", refused(null, true), listOf("$NAMES. "), listOf(VARIABLE)),
            )

        private fun bindings(): List<Arguments> =
            listOf(
                row(
                    "init beside a cluster",
                    Event.Setup.InitError(listOf("sshConfig"), true, "lab"),
                    listOf("  - sshConfig", "--clean", "stays bound to profile 'lab'"),
                    listOf("does not delete"),
                ),
                row(
                    "init, no cluster",
                    Event.Setup.InitError(listOf("sshConfig"), false, "lab"),
                    listOf(
                        "does not delete these files: move them, or use a new directory.",
                        "The directory stays bound to profile 'lab'; only 'easy-db-lab clean' unbinds it.",
                    ),
                    listOf("--clean"),
                ),
                row(
                    "bound by profile use",
                    Event.Setup.WorkspaceBound("/ws", "lab"),
                    listOf("Bound /ws to profile 'lab'", "profile use --global lab"),
                ),
                row(
                    "bound by init",
                    Event.Setup.WorkspaceBound("/ws", "lab", ProfileSource.ENVIRONMENT),
                    listOf("(from EASY_DB_LAB_PROFILE)", "only 'clean' unbinds it"),
                    listOf("--global"),
                ),
            )
    }
}
