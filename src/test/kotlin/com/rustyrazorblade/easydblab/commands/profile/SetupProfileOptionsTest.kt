package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.StartupInputs
import com.rustyrazorblade.easydblab.common.StartupProfile
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File

/**
 * Guards the read of `profile setup --name` that `Main` makes before the Koin graph exists: which
 * argument lists name a profile, and that the name reaches the resolver as the command option.
 *
 * Strategy: one table of argument lists and the name each yields (null for none), covering the two
 * option forms, other options around it, other commands, and a missing value.
 */
class SetupProfileOptionsTest {
    @TempDir
    lateinit var root: File

    /**
     * Controls: disallow unmatched arguments (the rows with other options yield null); drop the
     * check of the first two words (the `exec` row yields `x`); let the parse error escape (the row
     * with no value throws).
     */
    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "profile setup --name lab|lab",
            "profile setup --name=lab|lab",
            "profile setup -h --name lab|lab",
            "profile setup --overwrite --name lab --x|lab",
            "profile setup --name lab --overwrite|lab",
            "profile setup|",
            "profile show --name lab|",
            "exec profile setup --name x|",
            "setup --name x|",
            "profile setup --name|",
        ],
    )
    fun `the name is read only from profile setup`(
        line: String,
        expected: String?,
    ) {
        assertThat(SetupProfileOptions.nameIn(line.split(" ").toTypedArray())).isEqualTo(expected)
    }

    /** Control: pass null to `StartupProfile.resolve`; the variable then wins. */
    @Test
    fun `profile setup --name lab resolves lab from COMMAND_OPTION`() {
        val inputs =
            StartupInputs(
                ProcessEnvironment(mapOf(Constants.Environment.PROFILE to "ops")),
                File(root, "ws").apply { mkdirs() },
                File(root, "home"),
            )

        val result = SetupProfileOptions.startupProfile(arrayOf("profile", "setup", "--name", "lab"), inputs)

        assertThat(result).isInstanceOfSatisfying(StartupProfile.Ready::class.java) {
            assertThat(it.profile).isEqualTo(ActiveProfile("lab", ProfileSource.COMMAND_OPTION))
        }
    }
}
