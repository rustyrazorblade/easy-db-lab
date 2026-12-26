package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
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
import picocli.CommandLine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/**
 * Guards `profile use`: it binds an unbound directory to a saved profile, never replaces a binding,
 * and with `--global` (or `--default`) writes `default-profile` and binds nothing.
 *
 * Strategy: one case per binding state of the directory (unbound, bound to the name, and the three
 * refusals in one table), one table over the two global option names, and one table over both
 * modes for the unsaved-name refusal.
 */
class ProfileUseTest : BaseKoinTest() {
    private val output = BufferedOutputHandler()

    override fun additionalTestModules(): List<Module> = listOf(module { single<OutputHandler> { output } })

    private val accountDefault: AccountDefaultProfile get() = AccountDefaultProfile(context.easyDbLabUserDirectory)

    private val localState: WorkspaceLocalStateFile get() = WorkspaceLocalStateFile(context.workingDirectory)

    private val bindingFile: File get() = File(context.workingDirectory, Constants.Workspace.LOCAL_STATE_FILE)

    @BeforeEach
    fun saveLab() {
        TestProfiles.storeWith(File(context.profilesDir, "lab"))
    }

    /** Runs `profile use` with [args], parsed as the CLI parses them. */
    private fun use(vararg args: String) {
        val command = ProfileUse()
        val parse: (Array<out String>) -> CommandLine.ParseResult = CommandLine(command)::parseArgs
        parse(args)
        command.execute()
    }

    /** Control: write `default-profile` in the default mode; it then exists. */
    @Test
    fun `a saved name binds an unbound directory and leaves default-profile`() {
        use("lab")

        assertThat(localState.read()).isEqualTo(StoredProfileName.Found("lab"))
        assertThat(accountDefault.file).doesNotExist()
    }

    /** Control: bind without checking the existing binding; the bind throws. */
    @Test
    fun `a directory already bound to the name is left as it is`() {
        localState.bind("lab")
        val before = bindingFile.readBytes()

        val printed = captureStdout { use("lab") }

        assertThat(bindingFile.readBytes()).isEqualTo(before)
        assertThat(printed).contains("is already bound to profile 'lab'")
    }

    /**
     * A directory bound to another profile, one whose binding cannot be read, and one that holds a
     * `state.json` with no binding each refuse and change nothing.
     *
     * Control: bind whatever the directory holds (the bound row replaces the file; the cluster row
     * writes one).
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["bound to ops", "unreadable", "cluster with no binding"])
    fun `a directory that cannot be bound to the name refuses and changes nothing`(state: String) {
        when (state) {
            "bound to ops" -> localState.bind("ops")
            "unreadable" -> bindingFile.writeText("{ not json")
            else -> File(context.workingDirectory, CLUSTER_STATE).writeText("{}")
        }
        val before = bindingFile.takeIf { it.exists() }?.readBytes()

        assertThatThrownBy { use("lab") }.isInstanceOf(CommandFailedException::class.java)

        assertThat(bindingFile.takeIf { it.exists() }?.readBytes()).isEqualTo(before)
        assertThat(accountDefault.file).doesNotExist()
    }

    /** Control: bind with `--global` as well; a `state.local.json` then appears. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["--global", "--default"])
    fun `the global option writes default-profile and binds nothing`(option: String) {
        use(option, "lab")

        assertThat(accountDefault.read()).isEqualTo(StoredProfileName.Found("lab"))
        assertThat(bindingFile).doesNotExist()
        assertThat(output.messages.joinToString("\n")).contains("The default profile is now 'lab'.")
    }

    /** Control: skip the saved-name check; `nope` is then written in each mode. */
    @ParameterizedTest(name = "global: {0}")
    @ValueSource(booleans = [false, true])
    fun `an unsaved name is refused in both modes, naming the saved profiles`(global: Boolean) {
        val run = if (global) ({ use("--global", "nope") }) else ({ use("nope") })

        assertThatThrownBy { run() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("No saved profile is named 'nope'")
            .hasMessageContaining("Saved profiles: default, lab")
        assertThat(accountDefault.file).doesNotExist()
        assertThat(bindingFile).doesNotExist()
    }

    /** What [block] printed: the command prints its plain status line with println. */
    private fun captureStdout(block: () -> Unit): String {
        val original = System.out
        val captured = ByteArrayOutputStream()
        System.setOut(PrintStream(captured))
        try {
            block()
        } finally {
            System.setOut(original)
        }
        return captured.toString()
    }
}
