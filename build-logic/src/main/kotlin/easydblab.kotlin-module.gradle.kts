import io.gitlab.arturbosch.detekt.Detekt
import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The one set of build rules for every Kotlin module of easy-db-lab, the root module included.
//
// - Any JDK >= 21 compiles; the bytecode and the API surface are Java 21. Warnings are errors.
// - Two test tiers: `test` (unit, no Docker) and `integrationTest` (TestContainers, mock servers,
//   real sockets), in `src/integrationTest/kotlin`. `check` runs both. Every integration tier holds
//   the build's one Docker lock (DockerTestService), so two modules never run containers at once.
// - ktlint, and detekt with the shared config and no baseline: a finding is fixed in code.
// - Kover, with a floor each module sets in `moduleCoverage`; `check` fails below it.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jlleitschuh.gradle.ktlint")
    id("io.gitlab.arturbosch.detekt")
    id("org.jetbrains.kotlinx.kover")
}

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")
val jupiterVersion: String = catalog.findVersion("jupiter").get().requiredVersion

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
}

kotlin {
    // No fixed toolchain: compile with the developer's JDK (21 or newer, e.g. 25) while pinning
    // the bytecode target to 21 so artifacts run on older JVMs.
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        allWarningsAsErrors.set(true)
    }
}

// Both suites pin JUnit Jupiter to the catalog's version, so the suite DSL never falls back to its
// JUnit 4 default.
testing {
    suites {
        named<JvmTestSuite>("test") {
            useJUnitJupiter(jupiterVersion)
        }
        register<JvmTestSuite>("integrationTest") {
            useJUnitJupiter(jupiterVersion)
        }
    }
}

// The integration tier has every unit-tier dependency; a module adds its integration-only ones
// (TestContainers, the Fabric8 mock server, MockWebServer) to `integrationTestImplementation`
// only, so a container test cannot compile under `src/test`.
configurations["integrationTestImplementation"].extendsFrom(configurations["testImplementation"])
configurations["integrationTestRuntimeOnly"].extendsFrom(configurations["testRuntimeOnly"])

// The integration tier sees `internal` members of `main` and of the unit tier's helpers, and has
// their output on its classpaths, as the unit tier does for `main`.
kotlin.target.compilations.named("integrationTest") {
    associateWith(kotlin.target.compilations.getByName("main"))
    associateWith(kotlin.target.compilations.getByName("test"))
}

val dockerTests = dockerTestService()

tasks.named<Test>("integrationTest") {
    usesService(dockerTests)
}

tasks.named("check") {
    dependsOn(tasks.named("integrationTest"))
}

// Proves the line above holds after every module's own build script ran: the module's `check`
// must still reach its `integrationTest`. `check` runs this task.
val checkRunsIntegrationTests =
    tasks.register<CheckRunsIntegrationTests>(CHECK_RUNS_INTEGRATION_TESTS) {
        group = "Verification"
        description = "Fail when this module's check does not run its integrationTest"
        // Plain providers, not a map over the task providers: a value mapped from a task provider
        // carries a dependency on that task, and this task cannot depend on the `check` it serves.
        val moduleTasks = project.tasks
        integrationTestPath.set(provider { moduleTasks.getByName("integrationTest").path })
        reachableFromCheck.set(provider { reachableInModule(moduleTasks.getByName("check")) })
    }

tasks.named("check") {
    dependsOn(checkRunsIntegrationTests)
}

tasks.withType<Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed", "standardError")
        showExceptions = true
        showCauses = true
        showStackTraces = true
        exceptionFormat = TestExceptionFormat.FULL
    }
    reports {
        junitXml.required.set(true)
        html.required.set(true)
    }

    // Parallelism comes from forked JVMs, not in-JVM threads. Each fork has its own Koin
    // GlobalContext, so isolated tests never collide on shared global state, which is why in-JVM
    // parallel execution is off in junit-platform.properties. forkEvery reuses each JVM across many
    // classes to amortise JVM startup.
    val processors = Runtime.getRuntime().availableProcessors()
    maxParallelForks = (processors / 2).coerceAtLeast(1)
    forkEvery = 100

    doFirst {
        environment("EASY_DB_LAB_PROFILE", "default")
        environment("TESTCONTAINERS_RYUK_DISABLED", "true")
        // Docker Desktop points DOCKER_HOST at a per-user host socket that does not exist inside
        // its VM, where the containers run, so a container that bind-mounts the Docker socket must
        // use the canonical in-VM path.
        environment("TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE", "/var/run/docker.sock")

        println(
            """
            ========================================
            Test Execution Configuration:
              Available processors: $processors
              Max parallel forks: $maxParallelForks
            ========================================
            """.trimIndent(),
        )
    }
}

detekt {
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    // The plain `detekt` task, the one `check` runs, reads every source set, including one a module
    // adds itself (target-aws's `localStackFixtures`).
    source.setFrom(provider { the<SourceSetContainer>().map { "src/${it.name}/kotlin" } })
}

// detekt 1.23.8 bundles a Kotlin compiler that cannot run under a JDK newer than 22, so its tasks
// are off there. CI runs `check` on JDK 21, so static analysis still gates every PR. Remove this
// gate once detekt ships a stable JDK-25-capable release.
if (JavaVersion.current() > JavaVersion.VERSION_22) {
    logger.warn("$path: detekt is off under JDK ${JavaVersion.current()}; run detekt on JDK 21")
    tasks.withType<Detekt>().configureEach {
        enabled = false
    }
}

val moduleCoverage = extensions.create<ModuleCoverageExtension>("moduleCoverage")

// Root is the one manifest source (M4): every other module's jar is checked for a manifest
// resource or a reference to root's builder packages, and the provider-neutral module, which sets
// moduleContent.providerNeutral, for a provider-named class or package (ModuleContentRules).
val moduleContent = extensions.create<ModuleContentExtension>("moduleContent")
moduleContent.providerNeutral.convention(false)

if (project != rootProject) {
    val checkModuleContent =
        tasks.register<ModuleContentCheck>(CHECK_MODULE_CONTENT) {
            group = "Verification"
            description = "Fail when this module ships a manifest source or, if provider-neutral, a provider name"
            jar.set(tasks.named<Jar>("jar").flatMap { it.archiveFile })
            providerNeutral.set(moduleContent.providerNeutral)
        }
    tasks.named("check") {
        dependsOn(checkModuleContent)
    }
}

// Both checks run once the module's own build script has run, so they fail every task of the build,
// even one with no source.
afterEvaluate {
    // An unset floor would leave Kover's bound empty, and an empty bound verifies nothing.
    if (!moduleCoverage.lineFloor.isPresent || !moduleCoverage.branchFloor.isPresent) {
        throw GradleException(
            "$path must set moduleCoverage.lineFloor and moduleCoverage.branchFloor in its build script, " +
                "not in a later afterEvaluate",
        )
    }
    // No baseline, in any module: a detekt finding is fixed in code.
    tasks.withType<Detekt>().filter { it.baseline.isPresent }.forEach {
        throw GradleException("${it.path} has a detekt baseline; fix the findings in code instead")
    }
}

kover {
    reports {
        // These patterns apply to every module: no production class may be named *Mock*, *Test,
        // *_Factory or *_Impl, or sit in a .test or .mock package, or Kover silently skips it.
        filters {
            excludes {
                classes(
                    "*Test",
                    "*Test\$*",
                    "*.test.*",
                    "*Mock*",
                    "*\$\$*",
                    "*_Factory",
                    "*_Impl",
                    "*.BuildConfig",
                )
                packages("*.test", "*.mock")
            }
        }
        // `check` runs koverVerify for the total report: every test task of the module, and in the
        // root module every module it aggregates. The rules sit on the total report itself: a
        // convention plugin's common `reports.verify` rules never reach the verify task, which
        // then passes with no rule at all.
        total {
            verify {
                onCheck.set(true)
                rule("Minimal line coverage") {
                    bound {
                        minValue.set(moduleCoverage.lineFloor)
                        coverageUnits.set(CoverageUnit.LINE)
                        aggregationForGroup.set(AggregationType.COVERED_PERCENTAGE)
                    }
                }
                rule("Minimal branch coverage") {
                    bound {
                        minValue.set(moduleCoverage.branchFloor)
                        coverageUnits.set(CoverageUnit.BRANCH)
                        aggregationForGroup.set(AggregationType.COVERED_PERCENTAGE)
                    }
                }
            }
        }
    }
}
