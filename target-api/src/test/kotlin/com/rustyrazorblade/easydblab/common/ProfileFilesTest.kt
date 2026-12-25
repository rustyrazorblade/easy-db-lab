package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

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

    /**
     * Each way a `state.local.json` can be wrong reads as Unreadable, naming the file and a reason
     * built here, never the decoder's message or the file's text.
     *
     * Control: return `StoredProfileName.Absent` from the invalid-name branch (the `../x` row fails);
     * skip the unknown-key check (the `extra` row reads as `lab`); use the decoder's message as the
     * reason (the `{ not json` row's reason then holds `JSON input`).
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            """{"profile":"../x"}|it names '../x', which is not a valid profile name""",
            """{"profile":"lab","extra":1}|it holds the unknown key 'extra'""",
            """{ not json|it is not a JSON object""",
            """["lab"]|it is not a JSON object""",
            """{"profile":7}|it holds no "profile" string""",
            """{}|it holds no "profile" string""",
        ],
    )
    fun `a bad workspace file reads as Unreadable, naming the file and a reason built here`(
        text: String,
        reason: String,
    ) {
        val file = File(workspace, Constants.Workspace.LOCAL_STATE_FILE).apply { writeText(text) }

        val read = WorkspaceLocalStateFile(workspace).read()

        assertThat(read).isInstanceOfSatisfying(StoredProfileName.Unreadable::class.java) {
            assertThat(it.file).isEqualTo(file)
            assertThat(it.reason).startsWith(reason).doesNotContain("JSON input", "isLenient")
        }
    }

    /**
     * Total behavior over any file text: a read never throws, and a reason holds no control
     * character and never more of the file than a quoted value of at most 64 characters.
     *
     * Strategy: a seeded generator of texts that mix JSON fragments, control characters (ANSI
     * escapes among them) and long runs, written to both profile files.
     *
     * Control: quote the name without [ProfileName.quoted]; an escape or a long name then reaches the reason.
     */
    @Test
    fun `any file text reads without throwing, and its reason holds no control character and no long excerpt`() {
        val random = Random(SEED)
        repeat(CASES) {
            val text = generatedText(random)
            File(workspace, Constants.Workspace.LOCAL_STATE_FILE).writeText(text)
            AccountDefaultProfile(root).file.writeText(text)

            listOf(WorkspaceLocalStateFile(workspace).read(), AccountDefaultProfile(root).read())
                .filterIsInstance<StoredProfileName.Unreadable>()
                .forEach { read ->
                    if (text.length > MAX_QUOTED) {
                        assertThat(read.reason).describedAs("reason for %s", text).doesNotContain(text.take(MAX_QUOTED + 1))
                    }
                    assertThat(read.reason.none { it.isISOControl() }).describedAs("control character in %s", read.reason).isTrue()
                }
        }
    }

    /**
     * Control: drop the replacement (the escape and tab rows keep their control characters); replace
     * only control characters (the bidi row keeps its override); check each UTF-16 char instead of
     * each code point (the tag row keeps U+E0001, the smile row loses its emoji).
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "lab|lab",
            "a\u001b[31mb|a?[31mb",
            "tab\there|tab?here",
            "a\u202eb\u200bc\u2028d|a?b?c?d",
            "tag\uDB40\uDC01here|tag?here",
            "lone\uD800here|lone?here",
            "smile\uD83D\uDE00|smile\uD83D\uDE00",
        ],
    )
    fun `a quoted value has each control character replaced`(
        value: String,
        expected: String,
    ) {
        assertThat(ProfileName.quoted(value)).isEqualTo("'$expected'")
    }

    /**
     * The cut counts code points, so a surrogate pair at the limit stays whole and a value of
     * [MAX_QUOTED] pairs is not cut.
     *
     * Control: drop the cut (the long rows print whole); cut by UTF-16 chars (the pair rows split or
     * lose their pairs).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("cutCases")
    fun `a quoted value longer than the limit is cut at a code point`(
        case: String,
        value: String,
        expected: String,
    ) {
        assertThat(ProfileName.quoted(value)).describedAs(case).isEqualTo(expected)
    }

    /** A text of JSON fragments, a long run, and control characters, in a random order. */
    private fun generatedText(random: Random): String {
        val parts =
            listOf(
                """{"profile":"""",
                "\"}",
                "\u001b[2J",
                "\u0007",
                "\n",
                "../",
                "lab",
                ""","k":""",
                "y".repeat(LONG_RUN + random.nextInt(LONG_RUN)),
            )
        return (0 until random.nextInt(1, 8)).joinToString("") { parts[random.nextInt(parts.size)] }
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

    /** Control: quote the raw name in the account reader; the escape reaches the reason. */
    @Test
    fun `a bad account default names the rule with the name quoted`() {
        val account = AccountDefaultProfile(root)
        account.file.writeText("a\u001bb\n")

        assertThat(account.read()).isInstanceOfSatisfying(StoredProfileName.Unreadable::class.java) {
            assertThat(it.reason).isEqualTo("it names 'a?b', which is not a valid profile name (${ProfileName.RULE})")
        }
    }

    @Test
    fun `a written account default reads back`() {
        AccountDefaultProfile(root).write("lab")

        assertThat(AccountDefaultProfile(root).file.readText()).isEqualTo("lab\n")
        assertThat(AccountDefaultProfile(root).read()).isEqualTo(StoredProfileName.Found("lab"))
    }

    companion object {
        private const val SEED = 1398L
        private const val CASES = 500
        private const val LONG_RUN = 80
        private const val PAIR = "\uD83D\uDE00"

        @JvmStatic
        fun cutCases(): List<Arguments> {
            val max = Constants.ConfigPaths.PROFILE_QUOTED_VALUE_MAX
            val x = "x".repeat(max - 1)
            return listOf(
                Arguments.of("at the limit", "x".repeat(max), "'${"x".repeat(max)}'"),
                Arguments.of("one past the limit", "x".repeat(max + 1), "'${"x".repeat(max)}...'"),
                Arguments.of("a pair at the cut", "${x}${PAIR}y", "'${x}$PAIR...'"),
                Arguments.of("limit of pairs", PAIR.repeat(max), "'${PAIR.repeat(max)}'"),
            )
        }

        private const val MAX_QUOTED = Constants.ConfigPaths.PROFILE_QUOTED_VALUE_MAX
    }
}
