package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.koin.core.module.Module
import org.koin.dsl.module
import java.io.File

/**
 * Guards `profile use`: it writes only a saved profile to `default-profile`, and it says what still
 * overrides the new default, from facts read when it runs.
 *
 * Strategy: one case for the refusal and one for the write; each override line is a case where its
 * fact is set beside the base case, where it is not.
 */
class ProfileUseTest : BaseKoinTest() {
    private val output = BufferedOutputHandler()

    override fun additionalTestModules(): List<Module> = listOf(module { single<OutputHandler> { output } })

    private val accountDefault: AccountDefaultProfile get() = AccountDefaultProfile(context.easyDbLabUserDirectory)

    private val messages: String get() = output.messages.joinToString("\n")

    @BeforeEach
    fun saveLab() {
        TestProfiles.storeWith(File(context.profilesDir, "lab"))
    }

    private fun use(name: String) = ProfileUse().also { it.name = name }.execute()

    /** Control: skip the saved-name check; `nope` is then written. */
    @Test
    fun `an unknown name is refused, the saved names are listed, nothing is written`() {
        assertThatThrownBy { use("nope") }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("No saved profile is named 'nope'")
            .hasMessageContaining("Saved profiles: default, lab")
        assertThat(output.errors.map { it.first }).anySatisfy { assertThat(it).contains("'nope'") }
        assertThat(accountDefault.file).doesNotExist()
    }

    /** Control: write the name into the profile's directory instead of `default-profile`. */
    @Test
    fun `a saved name is written to default-profile`() {
        use("lab")

        assertThat(accountDefault.read()).isEqualTo(StoredProfileName.Found("lab"))
        assertThat(messages).contains("The default profile is now 'lab'.").doesNotContain("still overrides", "keeps")
    }

    /**
     * The variable overrides the default only when it names another profile; an empty one names none.
     *
     * Control: drop the variable branch (the `ops` row fails); drop the `!= name` filter (the `lab`
     * row fails); drop the `isNotEmpty` filter (the empty row fails).
     */
    @ParameterizedTest(name = "EASY_DB_LAB_PROFILE=''{0}''")
    @ValueSource(strings = ["ops", "lab", ""])
    fun `the env var line names the variable only when it names another profile`(variable: String) {
        getKoin().declare(ProcessEnvironment(mapOf(Constants.Environment.PROFILE to variable)), allowOverride = true)

        use("lab")

        val line = "${Constants.Environment.PROFILE} is set to '$variable', which still overrides the default in this shell."
        if (variable == "ops") assertThat(messages).contains(line) else assertThat(messages).doesNotContain("still overrides")
    }

    /**
     * The workspace keeps its own profile only when it names another one.
     *
     * Control: drop the workspace branch, or read the workspace once at startup (the `ops` row fails);
     * drop the `!= name` filter (the `lab` row fails).
     */
    @ParameterizedTest(name = "state.local.json names {0}")
    @ValueSource(strings = ["ops", "lab"])
    fun `the workspace line comes from a read when the command runs`(workspaceProfile: String) {
        WorkspaceLocalStateFile(context.workingDirectory).write(workspaceProfile)

        use("lab")

        if (workspaceProfile == "ops") {
            assertThat(messages).contains("This workspace keeps its profile 'ops'.")
        } else {
            assertThat(messages).doesNotContain("keeps its profile")
        }
    }

    /**
     * A workspace file that cannot be read still decides what a command run here does (it refuses),
     * so `profile use` names it with its remedy rather than saying nothing.
     *
     * Control: read an unreadable file as absent; no line names the file.
     */
    @Test
    fun `an unreadable state local json is named with its remedy`() {
        val file = File(context.workingDirectory, Constants.Workspace.LOCAL_STATE_FILE).apply { writeText("{ not json") }

        use("lab")

        assertThat(accountDefault.read()).isEqualTo(StoredProfileName.Found("lab"))
        assertThat(messages)
            .contains("The ${Constants.Workspace.LOCAL_STATE_FILE} file ${file.absolutePath} cannot be read")
            .contains("It must hold {\"profile\": \"<name>\"}, naming the profile this workspace was set up with")
            .doesNotContain("delete", "'clean'")
    }

    /**
     * The REPL keeps its profile until it restarts, so the line prints only there.
     *
     * Control: base the line on `context.profile != name` alone; the row outside the REPL fails.
     */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `the REPL line prints only in the REPL`(interactive: Boolean) {
        getKoin().declare(context.copy(isInteractive = interactive), allowOverride = true)

        use("lab")

        val line = "This REPL keeps the profile 'default' until it restarts."
        if (interactive) assertThat(messages).contains(line) else assertThat(messages).doesNotContain("REPL")
    }
}
