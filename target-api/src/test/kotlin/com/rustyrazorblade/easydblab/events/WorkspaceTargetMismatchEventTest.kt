package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.common.ProfileSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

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
     * A location mismatch with no workspace profile offers a profile at the workspace's location,
     * chosen the way the active source allows: `profile use` changes nothing while the variable or
     * the workspace file decides.
     *
     * Control: always offer `profile use` (the ENVIRONMENT and WORKSPACE rows fail); drop the
     * source from the text (every row fails on "(from").
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(ProfileSource::class)
    fun `a location mismatch with no workspace profile offers a profile at its location as the source allows`(source: ProfileSource) {
        val text =
            Event.Command
                .WorkspaceTargetMismatch(
                    workspaceProfile = null,
                    workspaceLocation = "aws us-west-2",
                    activeProfile = "lab",
                    activeSource = source,
                    activeLocation = "aws us-east-1",
                ).toDisplayString()

        assertThat(text)
            .contains("profile 'lab' (from ${source.displayName}) is at aws us-east-1")
            .contains("Run 'profile setup' to set the profile back to aws us-west-2")
            .doesNotContain("null")
        assertChoiceFollowsSource(text, source, "aws us-west-2")
    }

    /**
     * A refused restore says how to choose a profile at the backup's location, as the active source
     * allows. The `WORKSPACE` row is a forced restore into a workspace whose `state.local.json`
     * outranks `default-profile`.
     *
     * Control: always offer `profile use` (the ENVIRONMENT and WORKSPACE rows fail).
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(ProfileSource::class)
    fun `a refused restore offers a profile at the backup's location as the source allows`(source: ProfileSource) {
        val text =
            Event.Backup
                .RestoreLocationMismatch(
                    backupLocation = "aws eu-west-1",
                    activeProfile = "lab",
                    activeSource = source,
                    activeLocation = "aws us-west-2",
                ).toDisplayString()

        assertThat(text).contains("profile 'lab' (from ${source.displayName}) is at aws us-west-2")
        assertChoiceFollowsSource(text, source, "aws eu-west-1")
    }

    /** `profile use` is offered only when `default-profile` or the built-in profile decides. */
    private fun assertChoiceFollowsSource(
        text: String,
        source: ProfileSource,
        location: String,
    ) {
        when (source) {
            ProfileSource.ENVIRONMENT ->
                assertThat(text).contains("set EASY_DB_LAB_PROFILE to a profile at $location, or unset it").doesNotContain("profile use")
            ProfileSource.WORKSPACE ->
                assertThat(text)
                    .contains("state.local.json chooses the profile, so use a new workspace")
                    .contains("set EASY_DB_LAB_PROFILE to a profile at $location")
                    .doesNotContain("profile use")
            ProfileSource.COMMAND_OPTION, ProfileSource.ACCOUNT_DEFAULT, ProfileSource.BUILT_IN ->
                assertThat(text).contains("choose a profile at $location with 'easy-db-lab profile use <name>'")
        }
    }
}
