import org.assertj.core.api.Assertions.assertThat
import org.gradle.testkit.runner.GradleRunner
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
        val arguments: List<String> = emptyList(),
    ) {
        override fun toString() = description
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `each guard passes a compliant build and fails the rule it guards`(case: Case) {
        writeBuild(case)

        val runner =
            GradleRunner
                .create()
                .withProjectDir(projectDir)
                .withPluginClasspath()
                .withArguments(listOf(case.task, "--configuration-cache", "--stacktrace") + case.arguments)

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
                case.subprojects.mapKeys { (name, _) -> "${name.replace(':', '/')}/build.gradle.kts" } +
                case.extraFiles
        files.forEach { (path, text) ->
            projectDir.resolve(path).apply { parentFile.mkdirs() }.writeText(text)
        }
    }

    companion object {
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

        private val NEUTRAL = "${COMPLIANT}moduleContent { providerNeutral.set(true) }\n"

        private val BASELINE =
            """
            <?xml version="1.0" ?>
            <SmellBaseline><ManuallySuppressedIssues/><CurrentIssues/></SmellBaseline>
            """.trimIndent()

        // A class no test runs, so its module's line coverage is 0%.
        private val UNCOVERED_SOURCE =
            "src/main/kotlin/Uncovered.kt" to "/** Never called. */\nclass Uncovered {\n    fun value() = 1\n}\n"

        // A module whose integration tier holds a marker file for a few seconds and fails when another
        // module's marker is present: two tiers that ran at once would see each other's marker.
        private val HOLDS_LOCK =
            """
            $COMPLIANT
            tasks.named<Test>("integrationTest") {
                systemProperty("lockDir", rootDir.resolve("build/held").path)
                systemProperty("module", project.name)
            }
            """.trimIndent()

        private val HOLDS_LOCK_SOURCE =
            """
            import java.io.File
            import org.junit.jupiter.api.Test

            class HoldsLockTest {
                @Test
                fun runsAlone() {
                    val dir = File(System.getProperty("lockDir")).apply { mkdirs() }
                    val mine = File(dir, System.getProperty("module"))
                    fun others() = dir.listFiles().orEmpty().filter { it.name != mine.name }.map { it.name }
                    check(others().isEmpty()) { "integration tiers overlapped: " + others() }
                    mine.writeText("held")
                    Thread.sleep(HOLD_MILLIS)
                    check(others().isEmpty()) { "integration tiers overlapped: " + others() }
                    mine.delete()
                }

                private companion object {
                    const val HOLD_MILLIS = 4000L
                }
            }
            """.trimIndent()

        private const val HOLDS_LOCK_PATH = "src/integrationTest/kotlin/HoldsLockTest.kt"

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
                    description = "a module with a detekt baseline fails configuration, with no source",
                    rootScript = "${COMPLIANT}detekt { baseline = file(\"baseline.xml\") }\n",
                    task = "help",
                    expectedFailure = "has a detekt baseline; fix the findings in code instead",
                    extraFiles = mapOf("baseline.xml" to BASELINE),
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
                    description = "two modules' integration tiers run one after the other under --parallel",
                    rootScript = COMPLIANT,
                    task = "integrationTest",
                    expectedFailure = null,
                    subprojects = mapOf("first" to HOLDS_LOCK, "second" to HOLDS_LOCK),
                    extraFiles = mapOf("first/$HOLDS_LOCK_PATH" to HOLDS_LOCK_SOURCE, "second/$HOLDS_LOCK_PATH" to HOLDS_LOCK_SOURCE),
                    arguments = listOf("--parallel"),
                ),
                Case(
                    description = "a neutral module with neutral classes passes checkModuleContent",
                    rootScript = COMPLIANT,
                    task = ":api:checkModuleContent",
                    expectedFailure = null,
                    subprojects = mapOf("api" to NEUTRAL),
                    extraFiles = mapOf("api/src/main/kotlin/Neutral.kt" to "/** Neutral. */\nclass ClusterThing\n"),
                ),
                Case(
                    description = "a provider-named class in the neutral module fails checkModuleContent by name",
                    rootScript = COMPLIANT,
                    task = ":api:checkModuleContent",
                    expectedFailure = "provider-named class AwsThing.class (this module is provider-neutral)",
                    subprojects = mapOf("api" to NEUTRAL),
                    extraFiles = mapOf("api/src/main/kotlin/AwsThing.kt" to "/** A control. */\nclass AwsThing\n"),
                ),
                Case(
                    description = "a provider-named class outside the neutral module is allowed",
                    rootScript = COMPLIANT,
                    task = ":aws:checkModuleContent",
                    expectedFailure = null,
                    subprojects = mapOf("aws" to COMPLIANT),
                    extraFiles = mapOf("aws/src/main/kotlin/AwsThing.kt" to "/** Allowed here. */\nclass AwsThing\n"),
                ),
                Case(
                    description = "a kit resource in a module other than root fails checkModuleContent by name",
                    rootScript = COMPLIANT,
                    task = ":api:checkModuleContent",
                    expectedFailure = "manifest resource kits/x/kit.yaml (manifests come from root only)",
                    subprojects = mapOf("api" to NEUTRAL),
                    extraFiles = mapOf("api/src/main/resources/kits/x/kit.yaml" to "name: x\n"),
                ),
                Case(
                    description = "a class naming a root manifest builder package fails checkModuleContent",
                    rootScript = COMPLIANT,
                    task = ":api:checkModuleContent",
                    expectedFailure = "references com/rustyrazorblade/easydblab/configuration/loki/",
                    subprojects = mapOf("api" to NEUTRAL),
                    extraFiles =
                        mapOf(
                            "api/src/main/kotlin/UsesBuilder.kt" to
                                "/** A control. */\nclass UsesBuilder {\n    fun name() = " +
                                "com.rustyrazorblade.easydblab.configuration.loki.LokiManifestBuilder::class.java.name\n}\n",
                            "api/src/main/kotlin/LokiManifestBuilder.kt" to
                                "package com.rustyrazorblade.easydblab.configuration.loki\n\n" +
                                "/** Stands in for root's builder. */\nclass LokiManifestBuilder\n",
                        ),
                ),
                Case(
                    description = "a parent that only groups nested modules is not a module",
                    rootScript = "${COMPLIANT}registerEveryModuleChecksIntegrationTests()\n",
                    task = "everyModuleChecksIntegrationTests",
                    expectedFailure = null,
                    subprojects = mapOf("group:nested" to COMPLIANT),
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
