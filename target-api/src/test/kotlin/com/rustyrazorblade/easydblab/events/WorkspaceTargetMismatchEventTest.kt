package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.common.ProfileSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource

/**
 * The workspace check's refusal says which side differs from what the check set, never from the
 * display forms: two unequal locations may share one, and the remedy must still be the location's.
 * A name mismatch's remedy follows where the active name came from.
 */
class WorkspaceTargetMismatchEventTest {
    private fun nameMismatch(source: ProfileSource): String =
        Event.Command
            .WorkspaceTargetMismatch(
                workspaceProfile = "default",
                workspaceLocation = "aws us-west-2",
                activeProfile = "lab",
                activeSource = source,
            ).toDisplayString()

    @Test
    fun `the environment remedy names the variable`() {
        assertThat(nameMismatch(ProfileSource.ENVIRONMENT))
            .contains("uses profile 'default', but the active profile is 'lab' (from EASY_DB_LAB_PROFILE)")
            .contains("Unset EASY_DB_LAB_PROFILE, or set EASY_DB_LAB_PROFILE=default.")
            .doesNotContain("run the command again")
    }

    @ParameterizedTest
    @EnumSource(ProfileSource::class, names = ["WORKSPACE", "ACCOUNT_DEFAULT", "BUILT_IN", "COMMAND_OPTION"])
    fun `a file source says to run the command again`(source: ProfileSource) {
        assertThat(nameMismatch(source))
            .contains("(from ${source.displayName})")
            .contains("A profile file changed after this command started; run the command again, or restart the REPL.")
            .doesNotContain("EASY_DB_LAB_PROFILE")
    }

    @Test
    fun `a location mismatch with a workspace profile says to set the profile back, never to choose another`() {
        val text =
            Event.Command
                .WorkspaceTargetMismatch(
                    workspaceProfile = "default",
                    workspaceLocation = "aws us-west-2",
                    activeProfile = "default",
                    activeSource = ProfileSource.BUILT_IN,
                    activeLocation = "aws us-west-2",
                ).toDisplayString()

        assertThat(text)
            .contains("Run 'profile setup' to set the profile back to aws us-west-2, or use a new workspace.")
            .doesNotContain("profile use")
    }

    /**
     * A refused restore says how to choose a profile at the backup's location, as the active source
     * and the workspace's binding allow. A `WORKSPACE` row is a restore into a workspace whose
     * `state.local.json` outranks `default-profile`: bound, it keeps its profile, so only a new
     * workspace helps; unbound (no `state.json`), `EASY_DB_LAB_PROFILE` may choose another profile.
     *
     * Controls: always offer `profile use` (the ENVIRONMENT and WORKSPACE rows fail); ignore the
     * binding (one WORKSPACE row fails).
     */
    @ParameterizedTest(name = "{0}, bound {1}")
    @MethodSource("sourcesByBinding")
    fun `a refused restore offers a profile at the backup's location as the source and binding allow`(
        source: ProfileSource,
        bound: Boolean,
    ) {
        val text =
            Event.Backup
                .RestoreLocationMismatch(
                    backupLocation = "aws eu-west-1",
                    activeProfile = "lab",
                    activeSource = source,
                    activeLocation = "aws us-west-2",
                    workspaceBound = bound,
                ).toDisplayString()

        assertThat(text).contains("profile 'lab' (from ${source.displayName}) is at aws us-west-2")
        assertChoiceFollowsSource(text, source, bound, "aws eu-west-1")
    }

    /**
     * A forced restore into a workspace of another profile names both profiles and says the
     * workspace's profile never changes; it never offers to change the workspace's profile.
     *
     * Control: offer `profile use` in the text; the row fails.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(ProfileSource::class)
    fun `a restore into a bound workspace names both profiles and never offers to rebind it`(source: ProfileSource) {
        val text = Event.Backup.RestoreIntoBoundWorkspace("old", "lab", source).toDisplayString()

        assertThat(text)
            .contains("set up with profile 'old', but the active profile is 'lab' (from ${source.displayName})")
            .contains("A workspace's profile never changes: restore with profile 'old', or restore into a new workspace.")
            .doesNotContain("profile use", "delete", "'clean'")
    }

    /** `profile use` is offered only when `default-profile` or the built-in profile decides. */
    private fun assertChoiceFollowsSource(
        text: String,
        source: ProfileSource,
        bound: Boolean,
        location: String,
    ) {
        when (source) {
            ProfileSource.ENVIRONMENT ->
                assertThat(text).contains("set EASY_DB_LAB_PROFILE to a profile at $location, or unset it").doesNotContain("profile use")
            ProfileSource.WORKSPACE ->
                if (bound) {
                    assertThat(text)
                        .contains("state.local.json chooses the profile, and a workspace's profile never changes, so use a new workspace")
                        .doesNotContain("profile use", "EASY_DB_LAB_PROFILE")
                } else {
                    assertThat(text)
                        .contains("state.local.json chooses the profile, so set EASY_DB_LAB_PROFILE to a profile at $location")
                        .doesNotContain("profile use", "never changes")
                }
            ProfileSource.COMMAND_OPTION, ProfileSource.ACCOUNT_DEFAULT, ProfileSource.BUILT_IN ->
                assertThat(text).contains("choose a profile at $location with 'easy-db-lab profile use <name>'")
        }
    }

    companion object {
        /** Every source, in a workspace that holds a `state.json` and in one that does not. */
        @JvmStatic
        fun sourcesByBinding(): List<Arguments> =
            ProfileSource.entries.flatMap { source -> listOf(true, false).map { Arguments.of(source, it) } }
    }
}
