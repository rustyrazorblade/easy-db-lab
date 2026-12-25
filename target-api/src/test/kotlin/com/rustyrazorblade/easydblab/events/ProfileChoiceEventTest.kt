package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.common.ProfileName
import com.rustyrazorblade.easydblab.common.ProfileSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * The texts that tell a user which profiles exist: a refused `profile use` and a profile that is
 * not set up. Each lists the saved profiles, or says none is saved, and a refusal suggests only a
 * command that would be accepted.
 *
 * Strategy: one table per event, over a valid and an invalid name and an empty and a full list.
 */
class ProfileChoiceEventTest {
    /**
     * Control: drop the invalid-name branch (the `../x` rows suggest `profile setup --name ../x`);
     * drop the empty-list branch (the empty rows print "Saved profiles: .").
     */
    @ParameterizedTest(name = "{0} with {1}")
    @MethodSource("refusals")
    fun `a refused profile use lists the saved profiles and suggests only an accepted command`(
        name: String,
        saved: List<String>,
        expected: List<String>,
        absent: List<String>,
    ) {
        val text = Event.Setup.ProfileUseRefused(name, saved).toDisplayString()

        assertThat(text).contains(expected)
        absent.forEach { assertThat(text).doesNotContain(it) }
    }

    /** Control: drop the source from the text; drop the empty-list branch. */
    @ParameterizedTest(name = "{0} with {1}")
    @MethodSource("notSetUp")
    fun `a profile that is not set up names its source and the saved profiles`(
        source: ProfileSource,
        saved: List<String>,
        expected: String,
    ) {
        assertThat(Event.Setup.ProfileNotSetUp("prdo", source, saved).toDisplayString())
            .isEqualTo("Profile 'prdo' (from ${source.displayName}) is not set up, so setup starts for it. $expected")
    }

    companion object {
        private const val SETUP = "profile setup --name"

        @JvmStatic
        fun refusals(): List<Arguments> =
            listOf(
                Arguments.of(
                    "ops",
                    listOf("default", "lab"),
                    listOf("No saved profile is named 'ops'.", "Saved profiles: default, lab.", "$SETUP ops"),
                    emptyList<String>(),
                ),
                Arguments.of("ops", emptyList<String>(), listOf("No profile is saved.", "$SETUP ops"), listOf("Saved profiles")),
                Arguments.of(
                    "../x",
                    listOf("lab"),
                    listOf("'../x' is not a valid profile name (${ProfileName.RULE}).", "Saved profiles: lab."),
                    listOf(SETUP),
                ),
                Arguments.of("-x", emptyList<String>(), listOf("'-x' is not a valid profile name", "No profile is saved."), listOf(SETUP)),
            )

        @JvmStatic
        fun notSetUp(): List<Arguments> =
            listOf(
                Arguments.of(ProfileSource.ENVIRONMENT, listOf("prod"), "Saved profiles: prod."),
                Arguments.of(ProfileSource.WORKSPACE, emptyList<String>(), "No profile is saved."),
                Arguments.of(ProfileSource.ACCOUNT_DEFAULT, listOf("lab", "prod"), "Saved profiles: lab, prod."),
            )
    }
}
