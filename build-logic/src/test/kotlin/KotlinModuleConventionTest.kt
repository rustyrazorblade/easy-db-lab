import org.assertj.core.api.Assertions.assertThat
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * Builds a throwaway build that applies `easydblab.kotlin-module` and checks each guard of the
 * plugin against it: a build that keeps the rules passes, and each way of breaking a rule fails
 * with that guard's own message.
 *
 * The guards are what make the rules hold in every module, so a guard that stops firing would let
 * a module drop its integration tier, its coverage floor or its detekt findings without a failure.
 */
class KotlinModuleConventionTest {
    @TempDir
    lateinit var projectDir: File

    /** One fixture build, the task to run in it, and the failure it must end with (none: it passes). */
    data class Case(
        val description: String,
        val rootScript: String,
        val task: String,
        val expectedFailure: String?,
        val subprojects: Map<String, String> = emptyMap(),
        val extraFiles: Map<String, String> = emptyMap(),
        val needsDetekt: Boolean = false,
    ) {
        override fun toString() = description
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `each guard passes a compliant build and fails the rule it guards`(case: Case) {
        // The plugin turns detekt off on a JDK newer than 22, so its guard cannot fire there.
        assumeTrue(!case.needsDetekt || Runtime.version().feature() <= DETEKT_MAX_JDK, "detekt is off on this JDK")
        writeBuild(case)

        val runner =
            GradleRunner
                .create()
                .withProjectDir(projectDir)
                .withPluginClasspath()
                .withArguments(case.task, "--configuration-cache", "--stacktrace")

        when (val expected = case.expectedFailure) {
            null -> assertThat(runner.build().output).contains("BUILD SUCCESSFUL")
            else -> assertThat(runner.buildAndFail().output).contains(expected)
        }
    }

    private fun writeBuild(case: Case) {
        val includes = case.subprojects.keys.joinToString("\n") { "include(\"$it\")" }
        projectDir.resolve("settings.gradle.kts").writeText(
            """
            dependencyResolutionManagement {
                repositories { mavenCentral() }
                versionCatalogs { create("libs") { version("jupiter", "$jupiterVersion") } }
            }
            rootProject.name = "fixture"
            $includes
            """.trimIndent(),
        )
        projectDir.resolve("build.gradle.kts").writeText(case.rootScript)
        val files =
            mapOf("config/detekt/detekt.yml" to "") +
                case.subprojects.mapKeys { (name, _) -> "$name/build.gradle.kts" } +
                case.extraFiles
        files.forEach { (path, text) ->
            projectDir.resolve(path).apply { parentFile.mkdirs() }.writeText(text)
        }
    }

    companion object {
        private const val DETEKT_MAX_JDK = 22

        // The catalog's version, passed in by build-logic's build script, so a bump reaches the fixture.
        private val jupiterVersion: String =
            checkNotNull(System.getProperty("jupiterVersion")) { "build-logic sets the jupiterVersion system property" }

        private val PLUGIN = """plugins { id("easydblab.kotlin-module") }"""

        private val FLOOR =
            """
            moduleCoverage {
                lineFloor.set(0)
                branchFloor.set(0)
            }
            """.trimIndent()

        private val COMPLIANT = "$PLUGIN\n$FLOOR\n"

        private val BASELINE =
            """
            <?xml version="1.0" ?>
            <SmellBaseline><ManuallySuppressedIssues/><CurrentIssues/></SmellBaseline>
            """.trimIndent()

        // A class no test runs, so its module's line coverage is 0%.
        private val UNCOVERED_SOURCE =
            "src/main/kotlin/Uncovered.kt" to "/** Never called. */\nclass Uncovered {\n    fun value() = 1\n}\n"

        @JvmStatic
        fun cases(): List<Case> =
            listOf(
                Case(
                    description = "a module that keeps the rules runs integrationTest in check",
                    rootScript = COMPLIANT,
                    task = CHECK_RUNS_INTEGRATION_TESTS,
                    expectedFailure = null,
                ),
                Case(
                    description = "a module whose check no longer reaches integrationTest fails",
                    rootScript =
                        """
                        $PLUGIN
                        $FLOOR
                        tasks.named("check") {
                            setDependsOn(dependsOn.filterNot { (it as? TaskProvider<*>)?.name == "integrationTest" })
                        }
                        kover { reports { total { verify { onCheck.set(false) } } } }
                        """.trimIndent(),
                    task = CHECK_RUNS_INTEGRATION_TESTS,
                    expectedFailure = "check does not run :integrationTest",
                ),
                Case(
                    description = "a module with no coverage floor fails configuration",
                    rootScript = "$PLUGIN\n",
                    task = "help",
                    expectedFailure = "must set moduleCoverage.lineFloor and moduleCoverage.branchFloor",
                ),
                Case(
                    description = "a module with a detekt baseline fails detekt",
                    rootScript = "${COMPLIANT}detekt { baseline = file(\"baseline.xml\") }\n",
                    task = "detekt",
                    expectedFailure = "has a detekt baseline; fix the findings in code instead",
                    extraFiles =
                        mapOf(
                            "baseline.xml" to BASELINE,
                            "src/main/kotlin/Fixture.kt" to "/** A source for detekt to read. */\nclass Fixture\n",
                        ),
                    needsDetekt = true,
                ),
                Case(
                    description = "a module at its coverage floor passes koverVerify",
                    rootScript = COMPLIANT,
                    task = "koverVerify",
                    expectedFailure = null,
                    extraFiles = mapOf(UNCOVERED_SOURCE),
                ),
                Case(
                    description = "a module below its coverage floor fails koverVerify",
                    rootScript = "$PLUGIN\nmoduleCoverage {\n    lineFloor.set(100)\n    branchFloor.set(0)\n}\n",
                    task = "koverVerify",
                    expectedFailure = "Rule 'Minimal line coverage' violated",
                    extraFiles = mapOf(UNCOVERED_SOURCE),
                ),
                Case(
                    description = "a build whose every module applies the plugin passes the module list",
                    rootScript = "${COMPLIANT}registerEveryModuleChecksIntegrationTests()\n",
                    task = "everyModuleChecksIntegrationTests",
                    expectedFailure = null,
                    subprojects = mapOf("covered" to COMPLIANT),
                ),
                Case(
                    description = "a module that skips the plugin fails the module list by name",
                    rootScript = "${COMPLIANT}registerEveryModuleChecksIntegrationTests()\n",
                    task = "everyModuleChecksIntegrationTests",
                    expectedFailure = "do not apply easydblab.kotlin-module, so check does not run their integrationTest: :bare",
                    subprojects = mapOf("covered" to COMPLIANT, "bare" to "plugins { base }\n"),
                ),
            )
    }
}
