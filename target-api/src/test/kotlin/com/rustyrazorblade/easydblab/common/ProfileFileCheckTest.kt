package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * Guards which unreadable profile file [ProfileFileCheck] reports for each active source: a file
 * matters when its source is the active one or comes before it, and every call reads the files
 * again.
 *
 * Strategy: one table of active source by broken file, which is the whole input space, and one case
 * for a file repaired after the check was built.
 */
class ProfileFileCheckTest {
    @TempDir
    lateinit var root: File

    private val workspace: File get() = File(root, "ws").apply { mkdirs() }
    private val userDir: File get() = File(root, "user").apply { mkdirs() }

    private fun breakFile(source: ProfileSource) {
        when (source) {
            ProfileSource.WORKSPACE -> File(workspace, Constants.Workspace.LOCAL_STATE_FILE).writeText("{ not json")
            else -> AccountDefaultProfile(userDir).file.writeText("../x\n")
        }
    }

    /**
     * Controls: report no file ever; report only the active source's file; report every file unless
     * the source is the option or the variable. Each one fails some row.
     */
    @ParameterizedTest(name = "{1} broken, {0} active, reported: {2}")
    @MethodSource("table")
    fun `an unreadable file is a problem only for its own and later sources`(
        active: ProfileSource,
        broken: ProfileSource,
        reported: Boolean,
    ) {
        breakFile(broken)
        val name = if (active == ProfileSource.BUILT_IN) Constants.ConfigPaths.BUILT_IN_PROFILE else "lab"

        val problems = ProfileFileCheck(workspace, userDir).problems(ActiveProfile(name, active))

        assertThat(problems.map { it.source }).isEqualTo(if (reported) listOf(broken) else emptyList())
    }

    /** Control: read the files once in the constructor; the repaired file is still reported. */
    @Test
    fun `a file repaired after the check was built reads as no problem`() {
        breakFile(ProfileSource.ACCOUNT_DEFAULT)
        val check = ProfileFileCheck(workspace, userDir)
        assertThat(check.problems(ActiveProfile.BUILT_IN)).hasSize(1)

        AccountDefaultProfile(userDir).write("lab")

        assertThat(check.problems(ActiveProfile.BUILT_IN)).isEmpty()
    }

    companion object {
        /** Every active source by each broken file, with whether the file is reported. */
        @JvmStatic
        fun table(): List<Arguments> =
            listOf(
                Arguments.of(ProfileSource.COMMAND_OPTION, ProfileSource.WORKSPACE, false),
                Arguments.of(ProfileSource.COMMAND_OPTION, ProfileSource.ACCOUNT_DEFAULT, false),
                Arguments.of(ProfileSource.ENVIRONMENT, ProfileSource.WORKSPACE, false),
                Arguments.of(ProfileSource.ENVIRONMENT, ProfileSource.ACCOUNT_DEFAULT, false),
                Arguments.of(ProfileSource.WORKSPACE, ProfileSource.WORKSPACE, true),
                Arguments.of(ProfileSource.WORKSPACE, ProfileSource.ACCOUNT_DEFAULT, false),
                Arguments.of(ProfileSource.ACCOUNT_DEFAULT, ProfileSource.WORKSPACE, true),
                Arguments.of(ProfileSource.ACCOUNT_DEFAULT, ProfileSource.ACCOUNT_DEFAULT, true),
                Arguments.of(ProfileSource.BUILT_IN, ProfileSource.WORKSPACE, true),
                Arguments.of(ProfileSource.BUILT_IN, ProfileSource.ACCOUNT_DEFAULT, true),
            )
    }
}
