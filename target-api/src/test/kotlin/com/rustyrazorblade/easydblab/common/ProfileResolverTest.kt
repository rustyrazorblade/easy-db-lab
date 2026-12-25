package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.File

/**
 * Guards the order [ProfileResolver] reads its sources in, and what each source does with a value
 * it cannot use.
 *
 * Strategy: the precedence is one table over every subset of the four sources that can name a
 * profile, against a literal order, so each pair of sources is compared and a reordered
 * [ProfileSource] fails. The value rules (an empty variable, a bad typed name, a file that cannot be
 * used) are a case each.
 */
class ProfileResolverTest {
    /**
     * Each subset of the naming sources resolves to the first one in the literal order, or to the
     * built-in default when the subset is empty. Every source names its own profile, so the winner
     * shows in both the name and the source.
     *
     * Control: swap two entries of [ProfileSource], or move the option below the variable, or read
     * the workspace before the variable; the rows where both are set fail.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("subsets")
    fun `the first source in declaration order that names a profile wins`(present: Set<ProfileSource>) {
        val resolution = ProfileResolver.resolve(sourcesNaming(present))

        val winner = ORDER.firstOrNull { it in present }
        val expected = winner?.let { ActiveProfile(NAMES.getValue(it), it) } ?: ActiveProfile.BUILT_IN
        assertThat(resolution).isEqualTo(ProfileResolver.Resolution.Resolved(expected))
    }

    /** Control: remove `ifEmpty`; the empty value is then refused as a bad name. */
    @Test
    fun `an empty environment variable is treated as unset`() {
        val resolution =
            ProfileResolver.resolve(
                ProfileResolver.Sources(null, "", StoredProfileName.Absent, StoredProfileName.Found("acct")),
            )

        assertThat(resolution).isEqualTo(ProfileResolver.Resolution.Resolved(ActiveProfile("acct", ProfileSource.ACCOUNT_DEFAULT)))
    }

    /** Control: return the built-in default on an unreadable workspace file. */
    @Test
    fun `an unreadable workspace file falls through to the account default`() {
        val broken = StoredProfileName.Unreadable(File("/ws/state.local.json"), "bad")

        val resolution = ProfileResolver.resolve(ProfileResolver.Sources(null, null, broken, StoredProfileName.Found("acct")))

        assertThat(resolution).isEqualTo(ProfileResolver.Resolution.Resolved(ActiveProfile("acct", ProfileSource.ACCOUNT_DEFAULT)))
    }

    /** Control: return null for an unreadable account default too, and the built-in default is chosen. */
    @Test
    fun `an unreadable account default falls through to the built-in default`() {
        val broken = StoredProfileName.Unreadable(File("/home/.easy-db-lab/default-profile"), "bad")

        val resolution = ProfileResolver.resolve(ProfileResolver.Sources(null, null, StoredProfileName.Absent, broken))

        assertThat(resolution).isEqualTo(ProfileResolver.Resolution.Resolved(ActiveProfile.BUILT_IN))
    }

    /**
     * A typed name that breaks the rule is refused with one line naming the source, the value, the
     * rule and the remedy, even when a later source names a good profile.
     *
     * Control: fall through to the next source instead.
     */
    @ParameterizedTest
    @ValueSource(strings = ["../x", "-lab", "a/b", "lab name"])
    fun `a bad name from the option or the environment is refused, naming the source and the remedy`(bad: String) {
        val fromOption =
            ProfileResolver.resolve(
                ProfileResolver.Sources(bad, null, StoredProfileName.Absent, StoredProfileName.Found("acct")),
            )
        val fromEnv = ProfileResolver.resolve(ProfileResolver.Sources(null, bad, StoredProfileName.Absent, StoredProfileName.Found("acct")))

        assertThat(fromOption).isInstanceOfSatisfying(ProfileResolver.Resolution.Refused::class.java) {
            assertThat(it.message).startsWith("--name '$bad' is not a valid profile name").contains(ProfileName.RULE, "use a valid name")
        }
        assertThat(fromEnv).isInstanceOfSatisfying(ProfileResolver.Resolution.Refused::class.java) {
            assertThat(it.message)
                .startsWith("${Constants.Environment.PROFILE} '$bad' is not a valid profile name")
                .contains(ProfileName.RULE, "set it to a valid name, or unset it")
        }
    }

    companion object {
        /** The resolution order, written out: never computed from [ProfileSource.entries]. */
        private val ORDER =
            listOf(
                ProfileSource.COMMAND_OPTION,
                ProfileSource.ENVIRONMENT,
                ProfileSource.WORKSPACE,
                ProfileSource.ACCOUNT_DEFAULT,
                ProfileSource.BUILT_IN,
            )

        private val NAMES =
            mapOf(
                ProfileSource.COMMAND_OPTION to "from-option",
                ProfileSource.ENVIRONMENT to "from-env",
                ProfileSource.WORKSPACE to "from-workspace",
                ProfileSource.ACCOUNT_DEFAULT to "from-account",
            )

        private fun stored(
            source: ProfileSource,
            present: Set<ProfileSource>,
        ): StoredProfileName = if (source in present) StoredProfileName.Found(NAMES.getValue(source)) else StoredProfileName.Absent

        private fun sourcesNaming(present: Set<ProfileSource>) =
            ProfileResolver.Sources(
                commandOption = NAMES.getValue(ProfileSource.COMMAND_OPTION).takeIf { ProfileSource.COMMAND_OPTION in present },
                environmentValue = NAMES.getValue(ProfileSource.ENVIRONMENT).takeIf { ProfileSource.ENVIRONMENT in present },
                workspace = stored(ProfileSource.WORKSPACE, present),
                accountDefault = stored(ProfileSource.ACCOUNT_DEFAULT, present),
            )

        /** Every subset of the four sources that can name a profile, the empty set included. */
        @JvmStatic
        fun subsets(): List<Arguments> {
            val naming = NAMES.keys.toList()
            return (0 until (1 shl naming.size)).map { mask ->
                Arguments.of(naming.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet())
            }
        }
    }
}
