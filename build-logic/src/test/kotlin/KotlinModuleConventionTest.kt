import org.assertj.core.api.Assertions.assertThat
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * Builds one throwaway module that applies `easydblab.kotlin-module` and checks each guard of the
 * plugin against it: a module that keeps the rules passes, and each way of breaking a rule fails
 * with that guard's own message.
 *
 * The guards are what make the rules hold in every module, so a guard that stops firing would let
 * a module drop its integration tier, its coverage floor or its detekt findings without a failure.
 */
class KotlinModuleConventionTest {
    @TempDir
    lateinit var projectDir: File

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `each guard passes a compliant module and fails the rule it guards`(
        description: String,
        moduleScript: String,
        extraFiles: Map<String, String>,
        task: String,
        expectedFailure: String?,
    ) {
        writeBuild(moduleScript, extraFiles)

        val runner =
            GradleRunner
                .create()
                .withProjectDir(projectDir)
                .withPluginClasspath()
                .withArguments(task, "--configuration-cache", "--stacktrace")

        when (expectedFailure) {
            null -> assertThat(runner.build().output).contains("BUILD SUCCESSFUL")
            else -> assertThat(runner.buildAndFail().output).contains(expectedFailure)
        }
    }

    private fun writeBuild(
        moduleScript: String,
        extraFiles: Map<String, String>,
    ) {
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            dependencyResolutionManagement {
                repositories { mavenCentral() }
                versionCatalogs { create("libs") { version("jupiter", "$JUPITER_VERSION") } }
            }
            rootProject.name = "fixture"
            """.trimIndent(),
        )
        projectDir.resolve("build.gradle.kts").writeText(moduleScript)
        projectDir.resolve("config/detekt").mkdirs()
        projectDir.resolve("config/detekt/detekt.yml").writeText("")
        extraFiles.forEach { (path, text) ->
            projectDir.resolve(path).apply { parentFile.mkdirs() }.writeText(text)
        }
    }

    companion object {
        private const val JUPITER_VERSION = "6.1.2"

        private val PLUGIN = """plugins { id("easydblab.kotlin-module") }"""

        private val FLOOR =
            """
            moduleCoverage {
                lineFloor.set(0)
                branchFloor.set(0)
            }
            """.trimIndent()

        private val BASELINE =
            """
            <?xml version="1.0" ?>
            <SmellBaseline><ManuallySuppressedIssues/><CurrentIssues/></SmellBaseline>
            """.trimIndent()

        @JvmStatic
        fun cases(): List<Arguments> =
            listOf(
                Arguments.of(
                    "a module that keeps the rules runs integrationTest in check",
                    "$PLUGIN\n$FLOOR\n",
                    emptyMap<String, String>(),
                    CHECK_RUNS_INTEGRATION_TESTS,
                    null,
                ),
                Arguments.of(
                    "a module whose check no longer reaches integrationTest fails",
                    """
                    $PLUGIN
                    $FLOOR
                    tasks.named("check") {
                        setDependsOn(dependsOn.filterNot { (it as? TaskProvider<*>)?.name == "integrationTest" })
                    }
                    kover { reports { total { verify { onCheck.set(false) } } } }
                    """.trimIndent(),
                    emptyMap<String, String>(),
                    CHECK_RUNS_INTEGRATION_TESTS,
                    "check does not run :integrationTest",
                ),
                Arguments.of(
                    "a module with no coverage floor fails configuration",
                    "$PLUGIN\n",
                    emptyMap<String, String>(),
                    "help",
                    "must set moduleCoverage.lineFloor and moduleCoverage.branchFloor",
                ),
                Arguments.of(
                    "a module with a detekt baseline fails detekt",
                    "$PLUGIN\n$FLOOR\ndetekt { baseline = file(\"baseline.xml\") }\n",
                    mapOf(
                        "baseline.xml" to BASELINE,
                        "src/main/kotlin/Fixture.kt" to "/** A source for detekt to read. */\nclass Fixture\n",
                    ),
                    "detekt",
                    "has a detekt baseline; fix the findings in code instead",
                ),
            )
    }
}
