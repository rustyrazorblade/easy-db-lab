import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction

/**
 * The rule behind `checkRootTestSdkImports`: root's test sources name no AWS SDK type. Root's
 * tests reach AWS through the `:target-aws` test fixtures, so a new SDK reference in root's tests
 * is AWS test code in the wrong module. The only root test files allowed to name the SDK are the
 * `Sdk` classes in `architecture/fixtures`, which give PackageBoundaryTest's SDK rule a control.
 *
 * The rule reads source text, not bytecode, so it sees an import (a wildcard one too) and a fully
 * qualified name in code. [KotlinCodeScanner] drops comment text and string text first, so a
 * logger name or an assertion message may still spell the package. A string template's `${...}`
 * expression is code, so the rule reads it.
 */
object TestSdkReferences {
    private const val SDK_PACKAGE = "software.amazon.awssdk"
    private val reference = Regex("""\b${Regex.escape(SDK_PACKAGE)}\b""")

    /** True for the PackageBoundaryTest fixtures, the root test files that may name the SDK. */
    fun isAllowed(relativePath: String): Boolean =
        relativePath.replace('\\', '/').substringAfterLast("/architecture/fixtures/", "").startsWith("Sdk")

    /** Each line of [text] that names the SDK in code, outside a string or a comment, as `path:line: text`. */
    fun references(
        relativePath: String,
        text: String,
    ): List<String> {
        if (isAllowed(relativePath)) return emptyList()
        val scanner = KotlinCodeScanner()
        return text.lines().mapIndexedNotNull { index, line ->
            "$relativePath:${index + 1}: ${line.trim()}".takeIf { reference.containsMatchIn(scanner.code(line)) }
        }
    }
}

/**
 * Reads Kotlin source one line at a time and keeps only its code. Comment text and string text are
 * dropped; a string template's `${...}` expression is kept, because it is code. A block comment or
 * a raw string can span lines, so the scanner carries its state from one line to the next: feed it
 * a file's lines in order, with one scanner per file. A backtick-quoted name is skipped whole.
 *
 * Root's tests have a second scanner, `architecture/KotlinCodeScan`, which keeps string text for
 * PackageBoundaryTest's literal rules. This build cannot share it, so a fix to how one reads
 * comments, strings, char literals or backtick names belongs in both.
 */
class KotlinCodeScanner {
    private enum class Mode { CODE, BLOCK_COMMENT, RAW_STRING }

    private var mode = Mode.CODE

    /** The code of [line], read in the state the lines before it left. */
    fun code(line: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < line.length) {
            i =
                when (mode) {
                    Mode.CODE -> inCode(line, i, out)
                    Mode.BLOCK_COMMENT -> inBlockComment(line, i)
                    Mode.RAW_STRING -> inRawString(line, i, out)
                }
        }
        return out.toString()
    }

    private fun inCode(
        line: String,
        i: Int,
        out: StringBuilder,
    ): Int =
        when {
            line.startsWith(LINE_COMMENT, i) -> line.length
            line.startsWith(BLOCK_START, i) -> enter(Mode.BLOCK_COMMENT, i + BLOCK_START.length)
            line.startsWith(RAW_QUOTE, i) -> enter(Mode.RAW_STRING, i + RAW_QUOTE.length)
            line[i] == '"' -> afterString(line, i + 1, out)
            line[i] == '\'' -> afterCharLiteral(line, i + 1)
            line[i] == '`' -> afterBacktickName(line, i + 1)
            else -> {
                out.append(line[i])
                i + 1
            }
        }

    private fun inBlockComment(
        line: String,
        i: Int,
    ): Int {
        val end = line.indexOf(BLOCK_END, i)
        return if (end < 0) line.length else enter(Mode.CODE, end + BLOCK_END.length)
    }

    private fun inRawString(
        line: String,
        i: Int,
        out: StringBuilder,
    ): Int =
        when {
            line.startsWith(RAW_QUOTE, i) -> enter(Mode.CODE, i + RAW_QUOTE.length)
            line.startsWith(TEMPLATE_START, i) -> afterTemplate(line, i + TEMPLATE_START.length, out)
            else -> i + 1
        }

    /** Skips a one-line string whose text starts at [start]; returns the index after its closing quote. */
    private fun afterString(
        line: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        var i = start
        while (i < line.length && line[i] != '"') {
            i =
                when {
                    line[i] == '\\' -> i + 2
                    line.startsWith(TEMPLATE_START, i) -> afterTemplate(line, i + TEMPLATE_START.length, out)
                    else -> i + 1
                }
        }
        return i + 1
    }

    /** Copies the template expression that starts at [start] to [out]; returns the index after its closing brace. */
    private fun afterTemplate(
        line: String,
        start: Int,
        out: StringBuilder,
    ): Int {
        var depth = 1
        var i = start
        while (i < line.length && depth > 0) {
            when (line[i]) {
                '{' -> depth++
                '}' -> depth--
            }
            i++
        }
        val end = if (depth == 0) i - 1 else i
        out.append(' ').append(line, start, end).append(' ')
        return i
    }

    /** Skips a character literal whose body starts at [start]; returns the index after its closing quote. */
    private fun afterCharLiteral(
        line: String,
        start: Int,
    ): Int {
        val bodyEnd = if (line.getOrNull(start) == '\\') start + 2 else start + 1
        val close = line.indexOf('\'', bodyEnd)
        return if (close < 0) line.length else close + 1
    }

    /**
     * Skips a backtick-quoted name whose text starts at [start], such as a test name; returns the
     * index after its closing backtick. Its text is a name, so an apostrophe or a comment opener in it opens
     * nothing.
     */
    private fun afterBacktickName(
        line: String,
        start: Int,
    ): Int {
        val close = line.indexOf('`', start)
        return if (close < 0) line.length else close + 1
    }

    private fun enter(
        next: Mode,
        index: Int,
    ): Int {
        mode = next
        return index
    }

    private companion object {
        const val LINE_COMMENT = "//"
        const val BLOCK_START = "/*"
        const val BLOCK_END = "*/"
        const val RAW_QUOTE = "\"\"\""
        const val TEMPLATE_START = "\${"
    }
}

/**
 * Fails, naming each line, when a root test source outside the PackageBoundaryTest fixtures names
 * an AWS SDK type; see [TestSdkReferences]. Root's `check` runs it.
 */
abstract class CheckTestSdkReferences : DefaultTask() {
    /** The root test source trees: `src/test/kotlin` and `src/integrationTest/kotlin`. */
    @get:InputFiles
    @get:SkipWhenEmpty
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** The project directory, which each reported path is relative to. */
    @get:Internal
    abstract val projectDirectory: DirectoryProperty

    @TaskAction
    fun verify() {
        val base = projectDirectory.get().asFile
        val problems =
            sources.asFileTree.files
                .filter { it.extension == "kt" }
                .sortedBy { it.path }
                .flatMap { file -> TestSdkReferences.references(file.relativeTo(base).path, file.readText()) }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "$path found AWS SDK references in root test sources (use the :target-aws test fixtures):\n" +
                    problems.joinToString("\n") { "  $it" },
            )
        }
    }
}

/** The name of the [CheckTestSdkReferences] task in the root module. */
const val CHECK_ROOT_TEST_SDK_IMPORTS = "checkRootTestSdkImports"
