package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.File
import java.nio.file.Files

/**
 * Guards the two profile files on disk: `state.local.json` ([WorkspaceLocalStateFile]) and
 * `default-profile` ([AccountDefaultProfile]). A read never throws, and a write never follows a link.
 *
 * Strategy: a write-then-read round trip for each file, a table of `default-profile` texts and what
 * each reads as, and one case each for the unknown key and the link.
 */
class ProfileFilesTest {
    @TempDir
    lateinit var root: File

    private val workspace: File get() = File(root, "ws").apply { mkdirs() }

    @Test
    fun `a written workspace profile reads back`() {
        WorkspaceLocalStateFile(workspace).write("lab")

        assertThat(WorkspaceLocalStateFile(workspace).read()).isEqualTo(StoredProfileName.Found("lab"))
    }

    /** Control: decode with `ignoreUnknownKeys = true`; the file then reads as `lab`. */
    @Test
    fun `an unknown key reads as Unreadable, naming the file`() {
        val file = File(workspace, Constants.Workspace.LOCAL_STATE_FILE).apply { writeText("""{"profile":"lab","extra":1}""") }

        val read = WorkspaceLocalStateFile(workspace).read()

        assertThat(read).isInstanceOfSatisfying(StoredProfileName.Unreadable::class.java) {
            assertThat(it.file).isEqualTo(file)
            assertThat(it.reason).contains("extra")
        }
    }

    /** Control: write with `File.writeText`, which follows the link and changes its target. */
    @Test
    fun `a write over a symbolic link replaces the link and leaves its target unchanged`() {
        val target = File(root, "target.json").apply { writeText("untouched") }
        val link = File(workspace, Constants.Workspace.LOCAL_STATE_FILE)
        Files.createSymbolicLink(link.toPath(), target.toPath())

        WorkspaceLocalStateFile(workspace).write("lab")

        assertThat(target.readText()).isEqualTo("untouched")
        assertThat(Files.isSymbolicLink(link.toPath())).isFalse()
        assertThat(WorkspaceLocalStateFile(workspace).read()).isEqualTo(StoredProfileName.Found("lab"))
    }

    /**
     * What each `default-profile` text reads as: a name with or without its newline, or absent when
     * blank.
     *
     * Control: remove the trim; the rows with a newline or spaces then read as unreadable.
     */
    @ParameterizedTest(name = "\"{0}\" reads as {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "lab\\n|lab",
            "lab|lab",
            "  lab  \\n|lab",
            "''|",
            "\\n|",
            "'   '|",
        ],
    )
    fun `a trailing newline and a blank file read as the name and as absent`(
        text: String,
        expected: String?,
    ) {
        val account = AccountDefaultProfile(root)
        account.file.writeText(text.replace("\\n", "\n"))

        assertThat(account.read()).isEqualTo(expected?.let { StoredProfileName.Found(it) } ?: StoredProfileName.Absent)
    }

    @Test
    fun `a written account default reads back`() {
        AccountDefaultProfile(root).write("lab")

        assertThat(AccountDefaultProfile(root).file.readText()).isEqualTo("lab\n")
        assertThat(AccountDefaultProfile(root).read()).isEqualTo(StoredProfileName.Found("lab"))
    }
}
