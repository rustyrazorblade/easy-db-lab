package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.common.ProfileSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * The workspace check's location refusal says to set the profile back, and a refused restore says
 * how to choose a profile at the backup's location as the source and the binding allow.
 */
class WorkspaceTargetMismatchEventTest {
    @Test
    fun `a location mismatch says to set the profile back, never to choose another`() {
        val text =
            Event.Command
                .WorkspaceTargetMismatch(
                    workspaceLocation = "aws us-west-2",
                    activeProfile = "default",
                    activeSource = ProfileSource.BUILT_IN,
                    activeLocation = "aws us-east-1",
                ).toDisplayString()

        assertThat(text)
            .contains("This workspace's cluster is at aws us-west-2, but profile 'default'")
            .contains("Run 'profile setup' to set the profile back to aws us-west-2, or use a new workspace.")
            .doesNotContain("profile use")
    }

    /**
     * A refused restore says how to choose a profile at the backup's location, as the active source
     * and the directory's binding allow. A bound directory keeps its profile, so only a new workspace
     * helps, whatever the source; an unbound one may choose with `EASY_DB_LAB_PROFILE` when that
     * decided, and otherwise with `profile use`, which binds it.
     *
     * Controls: always offer `profile use` (the ENVIRONMENT and bound rows fail); ignore the binding
     * (every bound row fails).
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

    /** A bound directory says to use a new workspace; `profile use` is offered only when no variable decides. */
    private fun assertChoiceFollowsSource(
        text: String,
        source: ProfileSource,
        bound: Boolean,
        location: String,
    ) {
        when {
            bound ->
                assertThat(text)
                    .contains("this directory is bound to its profile, and a workspace's profile never changes, so use a new workspace")
                    .doesNotContain("profile use", "set EASY_DB_LAB_PROFILE")
            source == ProfileSource.ENVIRONMENT ->
                assertThat(text).contains("set EASY_DB_LAB_PROFILE to a profile at $location, or unset it").doesNotContain("profile use")
            else ->
                assertThat(text).contains("choose a profile at $location with 'easy-db-lab profile use <name>', which binds this directory")
        }
    }

    companion object {
        /** Every source, in a bound directory and in an unbound one. */
        @JvmStatic
        fun sourcesByBinding(): List<Arguments> =
            ProfileSource.entries.flatMap { source -> listOf(true, false).map { Arguments.of(source, it) } }
    }
}
