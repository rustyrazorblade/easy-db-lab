package com.rustyrazorblade.easydblab.events

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The workspace check's refusal says which side differs from what the check set, never from the
 * display forms: two unequal locations may share one, and the remedy must still be the location's.
 */
class WorkspaceTargetMismatchEventTest {
    @Test
    fun `a location mismatch whose display forms are the same still gives the location remedy`() {
        val text =
            Event.Command
                .WorkspaceTargetMismatch(
                    workspaceProfile = "default",
                    workspaceLocation = "aws us-west-2",
                    activeProfile = "default",
                    activeLocation = "aws us-west-2",
                ).toDisplayString()

        assertThat(text)
            .contains("Run 'profile setup' to set the profile back to aws us-west-2")
            .contains("select a profile at aws us-west-2 with EASY_DB_LAB_PROFILE")
            .doesNotContain("EASY_DB_LAB_PROFILE=")
    }

    @Test
    fun `a profile mismatch names the workspace's profile to set`() {
        val text =
            Event.Command
                .WorkspaceTargetMismatch(
                    workspaceProfile = "default",
                    workspaceLocation = "aws us-west-2",
                    activeProfile = "lab",
                ).toDisplayString()

        assertThat(text)
            .contains("was created with profile 'default', but the active profile is 'lab'")
            .contains("Set EASY_DB_LAB_PROFILE=default")
            .doesNotContain("profile setup")
            .doesNotContain("null")
    }
}
