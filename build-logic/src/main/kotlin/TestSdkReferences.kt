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
 * The rule reads source text, not bytecode, so it sees an import and a fully qualified name in
 * code. It skips text inside a one-line string literal, raw or not, except a `${...}` template
 * expression, and after `//`, so a logger name or an assertion message may still spell the
 * package. A KDoc or block-comment line (one that starts with an asterisk or a slash and an
 * asterisk) is skipped up to the comment's end. Any other line is read as code, so the interior
 * of a multi-line raw string, or a comment line with no leading asterisk, that spells the package
 * fails the check: the rule errs toward a loud failure, never a silent pass.
 */
object TestSdkReferences {
    private const val SDK_PACKAGE = "software.amazon.awssdk"
    private val reference = Regex("""\b${Regex.escape(SDK_PACKAGE)}\.\w""")
    private val stringLiteral = Regex("\"\"\".*?\"\"\"|\"(?:[^\"\\\\]|\\\\.)*\"")
    private val templateExpression = Regex("""\$\{([^}]*)}""")

    /** True for the PackageBoundaryTest fixtures, the root test files that may name the SDK. */
    fun isAllowed(relativePath: String): Boolean =
        relativePath.replace('\\', '/').substringAfterLast("/architecture/fixtures/", "").startsWith("Sdk")

    /** Each line of [text] that names an SDK type outside a string or a comment, as `path:line: text`. */
    fun references(
        relativePath: String,
        text: String,
    ): List<String> =
        if (isAllowed(relativePath)) {
            emptyList()
        } else {
            text.lines().mapIndexedNotNull { index, line ->
                "$relativePath:${index + 1}: ${line.trim()}".takeIf { reference.containsMatchIn(code(line)) }
            }
        }

    /**
     * [line] without its comments and the text of its one-line string literals. A literal keeps its
     * `${...}` template expressions, which are code. A line that starts in a comment keeps only what
     * follows the comment's end on that line.
     */
    private fun code(line: String): String {
        val trimmed = line.trimStart()
        val afterComment =
            when {
                trimmed.startsWith("*") || trimmed.startsWith("/*") -> trimmed.substringAfter("*/", "")
                else -> line
            }
        return stringLiteral.replace(afterComment) { templateExpressions(it.value) }.substringBefore("//")
    }

    /** The `${...}` expressions of a string [literal], after an empty literal: the code a template runs. */
    private fun templateExpressions(literal: String): String =
        templateExpression.findAll(literal).joinToString(" ", prefix = "\"\" ") { it.groupValues[1] }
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
