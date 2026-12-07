import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * The source-text rule behind `checkRootTestSdkImports`, as one table: each row is a file path, a
 * piece of source (one line, or several when a comment or a raw string spans lines), and whether
 * the rule flags it. The rows that must pass matter as much as the ones
 * that must fail: a rule that flagged a logger name in a string or the PackageBoundaryTest fixtures
 * would fail root's build on code that is allowed.
 */
class TestSdkReferencesTest {
    data class Row(
        val path: String,
        val line: String,
        val flagged: Boolean,
    ) {
        override fun toString() = "$path: ${line.replace("\n", "\\n")} -> ${if (flagged) "flagged" else "allowed"}"
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    fun referencesFlagsSdkNamesInCodeOutsideTheFixtures(row: Row) {
        assertThat(TestSdkReferences.references(row.path, row.line).isNotEmpty()).isEqualTo(row.flagged)
    }

    companion object {
        private const val TEST = "src/test/kotlin/com/rustyrazorblade/easydblab"
        private const val IT = "src/integrationTest/kotlin/com/rustyrazorblade/easydblab"
        private const val IMPORT = "import software.amazon.awssdk.services.s3.S3Client"

        @JvmStatic
        fun rows(): List<Row> =
            listOf(
                Row("$TEST/commands/UpTest.kt", IMPORT, true),
                Row("$IT/commands/profile/SetupProfileIntegrationTest.kt", IMPORT, true),
                Row("$TEST/commands/UpTest.kt", "import software.amazon.awssdk.services.iam.IamClient as Iam", true),
                Row("$TEST/commands/UpTest.kt", "    val s3 = software.amazon.awssdk.services.s3.S3Client.create()", true),
                Row("$TEST/commands/UpTest.kt", "    val s3 = mock<software.amazon.awssdk.services.s3.S3Client>() // a mock", true),
                Row("$TEST/architecture/fixtures/SdkTypeInField.kt", IMPORT, false),
                Row("$TEST/architecture/fixtures/SdkOnlyInCatch.kt", IMPORT, false),
                Row("$TEST/architecture/fixtures/AwsRetryOutsideAdapter.kt", IMPORT, true),
                Row("$TEST/architecture/SdkHelper.kt", IMPORT, true),
                Row("$TEST/LogbackConfigurationTest.kt", "            \"software.amazon.awssdk.request\",", false),
                Row("$TEST/LogbackConfigurationTest.kt", "    getLogger(\"a \\\"quoted\\\" software.amazon.awssdk.auth\")", false),
                Row("$TEST/commands/UpTest.kt", "    // software.amazon.awssdk.services.s3.S3Client is not used here", false),
                Row("$TEST/commands/UpTest.kt", "/**\n * Names software.amazon.awssdk.services.s3.S3Client in KDoc.\n */", false),
                Row("$TEST/commands/UpTest.kt", "/* software.amazon.awssdk.core.SdkBytes */", false),
                Row("$TEST/commands/UpTest.kt", "/* a note */ val s3: software.amazon.awssdk.services.s3.S3Client = client", true),
                Row("$TEST/commands/UpTest.kt", "/**\n * A doc.\n */ val s3: software.amazon.awssdk.services.s3.S3Client = client", true),
                Row("$TEST/commands/UpTest.kt", "import software.amazon.awssdk.*", true),
                Row("$TEST/commands/UpTest.kt", "    val n = a\n        * software.amazon.awssdk.core.SdkBytes.SIZE", true),
                Row(
                    "$TEST/commands/UpTest.kt",
                    "val yaml =\n    \"\"\"\n    software.amazon.awssdk.s3 // and /* in text\n    \"\"\"",
                    false,
                ),
                Row(
                    "$TEST/commands/UpTest.kt",
                    "val glob = \"\"\"a/*\"\"\"\nval s3: software.amazon.awssdk.services.s3.S3Client = c",
                    true,
                ),
                Row("$TEST/commands/UpTest.kt", "    val q = '\"'; val s3: software.amazon.awssdk.services.s3.S3Client = c", true),
                Row("$TEST/commands/UpTest.kt", "val r = \"\${f { it }.let { software.amazon.awssdk.regions.Region.US_EAST_1 }}\"", true),
                Row("$TEST/commands/UpTest.kt", "    val r = \"\${software.amazon.awssdk.regions.Region.US_EAST_1}\"", true),
                Row("$TEST/commands/UpTest.kt", "    val r = \"\${region.id()} is not software.amazon.awssdk.regions\"", false),
                Row("$TEST/commands/UpTest.kt", "    val q = \"\"\"a \"quoted\" software.amazon.awssdk.auth\"\"\"", false),
                Row("$TEST/commands/UpTest.kt", "    val r = \"\"\"\${software.amazon.awssdk.regions.Region.US_EAST_1}\"\"\"", true),
                Row("$TEST/commands/UpTest.kt", "import com.rustyrazorblade.easydblab.AwsSdkStubs", false),
                Row("$TEST/commands/UpTest.kt", "    val name = \"software.amazon.awssdk\"", false),
                Row("$TEST/commands/UpTest.kt", "    val v = \"\${map[\"software.amazon.awssdk.x\"]}\"", false),
                Row(
                    "$TEST/commands/UpTest.kt",
                    "    val v = \"\${f(\"}\")}\"; val s3: software.amazon.awssdk.services.s3.S3Client = c",
                    true,
                ),
                Row("$TEST/commands/UpTest.kt", "val v = \"\"\"\${g(\"a\")} software.amazon.awssdk.x\"\"\"", false),
                Row("$TEST/commands/UpTest.kt", "fun `the test's dir`() = software.amazon.awssdk.regions.Region.US_EAST_1", true),
                Row(
                    "$TEST/commands/UpTest.kt",
                    "fun `matches a/* glob`() {\nval s3: software.amazon.awssdk.services.s3.S3Client = c",
                    true,
                ),
            )
    }
}
