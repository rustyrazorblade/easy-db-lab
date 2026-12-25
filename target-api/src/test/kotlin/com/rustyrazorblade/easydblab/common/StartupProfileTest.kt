package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.nio.file.Files

/**
 * Guards what a process starts with: the profile [StartupProfile.resolve] reads from the given
 * environment and the two profile files, and the user directory it finds them under. No case reads
 * the real environment or home directory; each passes a map and temporary directories.
 *
 * Strategy: the source order is [ProfileResolverTest]'s table. Here each case checks one input the
 * resolver cannot see: the environment map, the `--name` argument, where the user directory is, and
 * a file that is a link or a directory on disk.
 */
class StartupProfileTest {
    @TempDir
    lateinit var root: File

    private val workspace: File get() = File(root, "ws").apply { mkdirs() }
    private val home: File get() = File(root, "home").apply { mkdirs() }
    private val userDir: File get() = File(home, Constants.ConfigPaths.USER_DIR_NAME)

    private fun inputs(environment: Map<String, String> = emptyMap()) = StartupInputs(ProcessEnvironment(environment), workspace, home)

    private fun ready(result: StartupProfile): StartupProfile.Ready =
        result as? StartupProfile.Ready ?: error("expected Ready, got $result")

    /** Control: pass null for the environment value; the workspace file then wins. */
    @Test
    fun `EASY_DB_LAB_PROFILE from the ProcessEnvironment wins over state local json and default-profile`() {
        WorkspaceLocalStateFile(workspace).write("ws")
        AccountDefaultProfile(userDir).write("acct")

        val ready = ready(StartupProfile.resolve(null, inputs(mapOf(Constants.Environment.PROFILE to "lab"))))

        assertThat(ready.profile).isEqualTo(ActiveProfile("lab", ProfileSource.ENVIRONMENT))
    }

    /** Control: drop the `setupName` argument; the variable then wins. */
    @Test
    fun `the setup name resolves from COMMAND_OPTION`() {
        val ready = ready(StartupProfile.resolve("staging", inputs(mapOf(Constants.Environment.PROFILE to "lab"))))

        assertThat(ready.profile).isEqualTo(ActiveProfile("staging", ProfileSource.COMMAND_OPTION))
    }

    /** Control: build the message from the exception's `toString()` and stack trace. */
    @Test
    fun `a refusal is one line with no exception`() {
        val result = StartupProfile.resolve(null, inputs(mapOf(Constants.Environment.PROFILE to "../x")))

        assertThat(result).isInstanceOfSatisfying(StartupProfile.Refused::class.java) {
            assertThat(it.message)
                .doesNotContain("\n")
                .doesNotContain("Exception")
                .contains(Constants.Environment.PROFILE, "'../x'", "unset it")
        }
    }

    /** Control: read `System.getenv` for the user directory; the account default is then not found. */
    @Test
    fun `the user directory comes from EASY_DB_LAB_USER_DIR in the given environment`() {
        val elsewhere = File(root, "elsewhere")
        AccountDefaultProfile(elsewhere).write("acct")

        val ready = ready(StartupProfile.resolve(null, inputs(mapOf(Constants.Environment.USER_DIR to elsewhere.path))))

        assertThat(ready.userDirectory).isEqualTo(elsewhere)
        assertThat(ready.profile).isEqualTo(ActiveProfile("acct", ProfileSource.ACCOUNT_DEFAULT))
    }

    /** Control: keep a relative value relative; it then resolves against `user.dir`, not the start directory. */
    @Test
    fun `a relative EASY_DB_LAB_USER_DIR resolves against the start directory`() {
        val relative = File(workspace, "relative-user")
        AccountDefaultProfile(relative).write("acct")

        val ready = ready(StartupProfile.resolve(null, inputs(mapOf(Constants.Environment.USER_DIR to "relative-user"))))

        assertThat(ready.userDirectory).isEqualTo(relative)
        assertThat(ready.profile).isEqualTo(ActiveProfile("acct", ProfileSource.ACCOUNT_DEFAULT))
    }

    /**
     * An empty `EASY_DB_LAB_USER_DIR` is unset, as an empty `EASY_DB_LAB_PROFILE` is: `File("")`
     * would put the user directory in the process's current directory.
     *
     * Control: return the start directory as the user directory; and, for the empty row, read the
     * variable without `ifEmpty`.
     */
    @ParameterizedTest(name = "EASY_DB_LAB_USER_DIR {0}")
    @ValueSource(strings = ["unset", "empty"])
    fun `with EASY_DB_LAB_USER_DIR unset or empty, the user directory is home dot easy-db-lab and default-profile is read there`(
        variable: String,
    ) {
        AccountDefaultProfile(userDir).write("acct")
        val environment = if (variable == "empty") mapOf(Constants.Environment.USER_DIR to "") else emptyMap()

        val ready = ready(StartupProfile.resolve(null, inputs(environment)))

        assertThat(ready.userDirectory).isEqualTo(userDir)
        assertThat(ready.startDirectory).isEqualTo(workspace)
        assertThat(ready.profile).isEqualTo(ActiveProfile("acct", ProfileSource.ACCOUNT_DEFAULT))
    }

    /** Control: let the workspace path exception escape the read. */
    @Test
    fun `a state local json link out of the workspace reads as Unreadable and the profile resolves`() {
        val outside = File(root, "outside.json").apply { writeText("""{"profile":"evil"}""") }
        Files.createSymbolicLink(File(workspace, Constants.Workspace.LOCAL_STATE_FILE).toPath(), outside.toPath())

        assertThat(WorkspaceLocalStateFile(workspace).read()).isInstanceOf(StoredProfileName.Unreadable::class.java)
        assertThat(ready(StartupProfile.resolve(null, inputs())).profile).isEqualTo(ActiveProfile.BUILT_IN)
    }

    /**
     * A profile file that is a directory cannot be read as text, and the process still starts.
     *
     * Control: catch only `SerializationException` in the workspace reader, or nothing in the
     * account reader; the read then throws.
     */
    @ParameterizedTest
    @EnumSource(value = ProfileSource::class, names = ["WORKSPACE", "ACCOUNT_DEFAULT"])
    fun `a profile file that is a directory reads as Unreadable and the profile resolves`(source: ProfileSource) {
        val file =
            when (source) {
                ProfileSource.WORKSPACE -> File(workspace, Constants.Workspace.LOCAL_STATE_FILE)
                else -> AccountDefaultProfile(userDir).file
            }
        file.mkdirs()

        val read =
            when (source) {
                ProfileSource.WORKSPACE -> WorkspaceLocalStateFile(workspace).read()
                else -> AccountDefaultProfile(userDir).read()
            }

        assertThat(read).isInstanceOf(StoredProfileName.Unreadable::class.java)
        assertThat(ready(StartupProfile.resolve(null, inputs())).profile).isEqualTo(ActiveProfile.BUILT_IN)
    }

    /**
     * A file that names a bad profile is passed over, not refused: the user did not type it.
     *
     * Control: call `requireProfileName` (the throwing form) in the account default reader.
     */
    @Test
    fun `a bad name in state local json or default-profile falls through to the next source`() {
        File(workspace, Constants.Workspace.LOCAL_STATE_FILE).writeText("""{"profile":"../x"}""")
        userDir.mkdirs()
        AccountDefaultProfile(userDir).file.writeText("a/b\n")

        val ready = ready(StartupProfile.resolve(null, inputs()))

        assertThat(ready.profile).isEqualTo(ActiveProfile.BUILT_IN)
    }
}
