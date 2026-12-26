package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.io.File

/**
 * Guards when [ProfileFileCheck] reports an unreadable `default-profile`: only when the active
 * profile came from it or from a later source, and every call reads the file again.
 *
 * Strategy: one table over every active source, which is the whole input space, and one case for a
 * file repaired after the check was built.
 */
class ProfileFileCheckTest {
    @TempDir
    lateinit var userDir: File

    private fun active(source: ProfileSource) =
        ActiveProfile(if (source == ProfileSource.BUILT_IN) Constants.ConfigPaths.BUILT_IN_PROFILE else "lab", source)

    /** Control: drop the source filter (the option, variable and workspace rows fail). */
    @ParameterizedTest(name = "{0} active")
    @EnumSource(ProfileSource::class)
    fun `an unreadable default-profile is a problem only for its own and later sources`(source: ProfileSource) {
        AccountDefaultProfile(userDir).file.writeText("../x\n")

        val problem = ProfileFileCheck(userDir).problem(active(source))

        if (source >= ProfileSource.ACCOUNT_DEFAULT) {
            assertThat(problem?.source).isEqualTo(ProfileSource.ACCOUNT_DEFAULT)
        } else {
            assertThat(problem).isNull()
        }
    }

    /** Control: read the file once in the constructor; the repaired file is still reported. */
    @Test
    fun `a file repaired after the check was built reads as no problem`() {
        AccountDefaultProfile(userDir).file.writeText("../x\n")
        val check = ProfileFileCheck(userDir)
        assertThat(check.problem(ActiveProfile.BUILT_IN)).isNotNull()

        AccountDefaultProfile(userDir).write("lab")

        assertThat(check.problem(ActiveProfile.BUILT_IN)).isNull()
    }
}
