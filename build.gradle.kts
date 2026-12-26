import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

buildscript {
    repositories {
        mavenCentral()
    }
}

plugins {
    idea
    application
    // The JVM target, warnings as errors, both test tiers, ktlint, detekt (no baseline) and Kover.
    id("easydblab.kotlin-module")
    id("easydblab.kotlin-serialization")
    alias(libs.plugins.shadow)
    alias(libs.plugins.versions)
    alias(libs.plugins.jib)
    alias(libs.plugins.ktor)
}

// Configuration for OpenTelemetry Java agent
val otelAgentConfig: Configuration =
    configurations.create("otelAgentConfig") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }

val copyOtelAgent =
    tasks.register<Copy>("copyOtelAgent") {
        from(otelAgentConfig)
        into("${project.layout.buildDirectory.get()}/otel-agent")
        rename { "opentelemetry-javaagent.jar" }
    }

dependencies {
    otelAgentConfig("io.opentelemetry.javaagent:opentelemetry-javaagent:${libs.versions.opentelemetry.agent.get()}")
}

// The account compactor's lease agent, a shadow jar built by `:compactor-lease`. It ships next to
// the OTel agent in the Jib image (`/agents`); in the distribution it is the only file in
// `agents/`. `CompactorAgentInstaller` uploads it to each cluster's control node.
val copyCompactorLeaseAgent =
    tasks.register<Copy>("copyCompactorLeaseAgent") {
        from(project(":compactor-lease").tasks.named("shadowJar"))
        into(layout.buildDirectory.dir("compactor-lease-agent"))
    }

group = "com.rustyrazorblade"

tasks.withType<ShadowJar> {
    isZip64 = true
    mergeServiceFiles()
    // Drop the stray `logback.xml` shipped by `swagger-codegen-generators` so it can't become
    // the fat jar's default logback config. Our config is `easydblab-logback.xml`, so this
    // exclude only removes the dependency's copy.
    exclude("logback.xml")
}

application {
    applicationName = "easy-db-lab"
    mainClass.set("com.rustyrazorblade.easydblab.MainKt")
    applicationDefaultJvmArgs =
        listOf(
            // NOTE: The OTel `-javaagent` flag is NOT declared here. Gradle 9's start-script
            // template runs DEFAULT_JVM_OPTS through an xargs|sed|eval pipeline that escapes
            // every `$`, so a `$APP_HOME` reference would reach java as a literal path and the
            // VM would abort on a missing agent jar. The agent flag is appended in the
            // `startScripts` doLast below, where `$APP_HOME` is expanded before that pipeline.
            // Class-data sharing off. The OTel agent appends to the bootstrap classpath, and with
            // CDS on the JVM prints "Sharing is only supported for boot loader classes because
            // bootstrap classpath has been appended" on every run.
            "-Xshare:off",
            "-Deasydblab.ami.name=rustyrazorblade/images/easy-db-lab-cassandra-amd64-$version",
            "-Deasydblab.version=$version",
            // Pin logback to our config by a unique name. On the installDist/distribution
            // classpath, `swagger-codegen-generators` (pulled in by the swaggerUI route) also
            // ships a `logback.xml`; with two `logback.xml` resources logback prints a WARN and
            // dumps its full status to the console on every run. A uniquely-named config makes
            // logback load ours via a single lookup and skip the duplicate scan entirely.
            "-Dlogback.configurationFile=easydblab-logback.xml",
        )
}

ktor {
    openApi {
        enabled = true
        codeInferenceEnabled = true
    }
    fatJar {
        archiveFileName.set("${project.name}-${project.version}-all.jar")
    }
}

tasks.named<CreateStartScripts>("startScripts") {
    doLast {
        // Update the Unix / Mac / Linux start script.
        //
        // Append a second DEFAULT_JVM_OPTS assignment so that `$APP_HOME` is expanded by the
        // shell (APP_HOME is already resolved at this point in the script) BEFORE Gradle's
        // xargs|sed|eval arg-splitting pipeline runs. Args placed in `applicationDefaultJvmArgs`
        // are treated literally by that pipeline, so `$APP_HOME` cannot be referenced there —
        // both the apphome system property and the OTel java agent path are injected here.
        val agentOpts =
            "DEFAULT_JVM_OPTS=\"\$DEFAULT_JVM_OPTS -Deasydblab.apphome=\$APP_HOME " +
                "-javaagent:\$APP_HOME/lib/opentelemetry-javaagent.jar\""

        // The agent's exporters default to OTLP on localhost:4318. With no collector there, every
        // export fails and the agent prints a stack trace to stderr on every run — the normal case
        // for a Homebrew user. So the exporters stay off unless the user configured an OTLP
        // endpoint or picked exporters. The agent reads system properties ahead of environment
        // variables, so this check must run here: an unconditional -D would override a user's
        // OTEL_* configuration. A user who sets any of these variables gets the agent's own
        // defaults and its own error reporting.
        val otelExportVars =
            listOf(
                "OTEL_EXPORTER_OTLP_ENDPOINT",
                "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT",
                "OTEL_EXPORTER_OTLP_METRICS_ENDPOINT",
                "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT",
                "OTEL_TRACES_EXPORTER",
                "OTEL_METRICS_EXPORTER",
                "OTEL_LOGS_EXPORTER",
            ).joinToString("") { "\${$it}" }
        val otelExportDefaults =
            listOf(
                "# No OTLP endpoint or exporter configured: load the agent but export nothing, and",
                "# silence its logger (the version banner), instead of failing against localhost:4318.",
                "if [ -z \"$otelExportVars\" ]; then",
                "    DEFAULT_JVM_OPTS=\"\$DEFAULT_JVM_OPTS -Dotel.traces.exporter=none " +
                    "-Dotel.metrics.exporter=none -Dotel.logs.exporter=none\"",
                "    if [ -z \"\$OTEL_JAVAAGENT_LOGGING\" ]; then",
                "        DEFAULT_JVM_OPTS=\"\$DEFAULT_JVM_OPTS -Dotel.javaagent.logging=none\"",
                "    fi",
                "fi",
            ).joinToString("\n")

        val regex = "^(DEFAULT_JVM_OPTS=.*)".toRegex(RegexOption.MULTILINE)
        val body = unixScript.readText()
        val newBody = regex.replace(body) { match -> "${match.value}\n$agentOpts\n$otelExportDefaults" }
        unixScript.writeText(newBody)

        // This needs to be updated for windows
    }
}

// Test tiering: a fast UNIT tier (`test`, no Docker) and a slow INTEGRATION tier
// (`integrationTest`, in `src/integrationTest/kotlin`), both from the `easydblab.kotlin-module`
// convention plugin, which also puts the integration tier in `check`. The three integration-only
// dependencies are scoped to that suite below, so a container test cannot compile under `src/test`.

// In this section you declare the dependencies for your production and test code
dependencies {
    // Logging
    implementation(libs.bundles.logging)

    // CLI and UI
    implementation(libs.picocli)
    implementation(libs.jline)
    implementation(libs.mordant)

    // Utilities
    implementation(libs.classgraph)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commons.io)
    implementation(libs.commons.text)

    // Docker
    implementation(libs.bundles.docker)

    // HTTP Client (OkHttp for SOCKS proxy support)
    implementation(libs.okhttp)

    // Project dependencies
    implementation(project(":compactor-lease"))
    implementation(project(":target-api"))
    // The AWS target, with the AWS library (:aws-common) it exposes. The AWS SDK is their dependency, not root's: a root main class that imports
    // software.amazon.awssdk does not compile. Root goes runtimeOnly on target modules in #1307.
    implementation(project(":target-aws"))

    // Jackson
    implementation(libs.bundles.jackson)

    // SSH
    implementation(libs.bundles.sshd)

    // Resilience4j
    implementation(libs.bundles.resilience4j)

    // Ktor
    implementation(libs.bundles.ktor)

    // Koin Dependency Injection
    implementation(platform(libs.koin.bom))
    implementation(libs.bundles.koin)

    // Kotlinx Serialization
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kaml)
    implementation(libs.snakeyaml)
    implementation(libs.kotlinx.coroutines.core)

    // Kubernetes
    implementation(libs.fabric8.kubernetes.client)

    // Redis (Event Bus)
    implementation(libs.jedis)

    // Cassandra Driver
    implementation(libs.cassandra.driver.core)
    implementation(libs.presto.jdbc)
    implementation(libs.trino.jdbc)
    implementation(libs.clickhouse.jdbc)
    implementation(libs.mysql.connector.j)
    implementation(libs.postgresql.jdbc)
    implementation(libs.ignite3.jdbc)

    // Testing — shared across BOTH tiers (unit `test` + `integrationTest`). The
    // integrationTest source set inherits these via `extendsFrom(testImplementation)`
    // wired below.
    testImplementation(libs.archunit.junit5)
    testImplementation(libs.kotlin.reflect)
    testImplementation(libs.bundles.testing)
    testImplementation(libs.bundles.koin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    // The conditional-write contract and its in-memory adapter, shared by both tiers.
    testImplementation(testFixtures(project(":compactor-lease")))
    // The neutral test helpers (InMemoryObjectStore and the rest), shared by both tiers.
    testImplementation(testFixtures(project(":target-api")))
    // The AWS test helpers (the mocked AWS bindings and the stubs over them), shared by both tiers.
    // They expose no SDK type, and the SDK is not on root's test compile classpath, so a root test that
    // names an SDK type does not compile. The SDK rules and their controls are in :aws-common.
    testImplementation(testFixtures(project(":target-aws")))

    // Integration-tier-only dependencies. Deliberately scoped to `integrationTest` and NOT
    // to `testImplementation` so that a container / mock-server test can no longer COMPILE
    // under `src/test`. This is the structural enforcement of the tiering split: any test
    // that reaches for TestContainers, the Fabric8 mock server, or MockWebServer must live
    // in `src/integrationTest`.
    "integrationTestImplementation"(libs.bundles.testcontainers)
    "integrationTestImplementation"(libs.fabric8.kubernetes.server.mock)
    "integrationTestImplementation"(libs.okhttpMockwebserver)
    // The LocalStack container behind neutral helpers (SharedLocalStack, LocalStackS3, LocalStackAws). Only this tier
    // depends on it, so a unit test that names them does not compile.
    "integrationTestImplementation"(project(":target-aws")) {
        capabilities { requireFeature("local-stack-fixtures") }
    }

    // The production code and the unit tier's helpers (BaseKoinTest, MockSSHClient, the AssertJ
    // assertions, TestPrompter) reach the integration tier through the convention plugin's
    // `associateWith(main)` / `associateWith(test)` wiring, so no project()/test-output dependency.
}

sourceSets {
    named("main") {
        java.srcDirs("src/main/kotlin")
        resources.srcDirs("build/aws")
    }
    named("test") {
        java.srcDirs("src/test/kotlin")
    }
    named("integrationTest") {
        java.srcDirs("src/integrationTest/kotlin")
    }
}

// The core Grafana dashboards live in the top-level `dashboards/` tree, one subdirectory per
// Grafana folder. They are copied onto the classpath under a `dashboards/` prefix (not merged
// into the root like a resource srcDir would) so GrafanaDashboardCatalog can discover every
// folder and file with a single ClassGraph scan of that one path.
tasks.named<ProcessResources>("processResources") {
    from("dashboards") {
        into("dashboards")
        exclude("CLAUDE.md")
    }
}

// Several unit tests read the source tree off the filesystem instead of the classpath:
// NoVictoriaReferencesTest scans most roots below for stale backend names, KitFlagsDocumentedTest
// reads the kit user guides under docs/, DevLauncherTelemetryTest runs bin/easy-db-lab, the
// dashboard tests read dashboards/, the packer tests (NodeTenantRuleTest, CassandraJmxRulesTest, EbpfExporterManifestBuilderTest)
// read packer/, and NodeTuningReservedPortsTest reads Kotlin source text under src/main. Gradle
// can't infer those reads, so without declaring them an edit to a scanned file (a test plan, a
// doc page, a comment) would be masked by an up-to-date or cached test result. When a test starts
// reading another path off disk, add it here.
// When a tree or file is removed from the repo, remove its entry too: a missing input fails the task.
val sourceTreesReadByTests =
    mapOf(
        "mainSourceTree" to "src/main",
        "compactorLeaseMainSourceTree" to "compactor-lease/src/main",
        "targetApiMainSourceTree" to "target-api/src/main",
        "awsCommonMainSourceTree" to "aws-common/src/main",
        "targetAwsMainSourceTree" to "target-aws/src/main",
        "dashboardsTree" to "dashboards",
        "packerTree" to "packer",
        "binTree" to "bin",
        "docsTree" to "docs",
        "testPlansTree" to "test-plans",
        "claudeAgentsTree" to ".claude/agents",
        "claudeCommandsTree" to ".claude/commands",
        "claudeSkillsTree" to ".claude/skills",
    )
val sourceFilesReadByTests =
    mapOf(
        "rootClaudeMd" to "CLAUDE.md",
        "rootBuildScript" to "build.gradle.kts",
    )

tasks.named<Test>("test") {
    // Unit tier only. Gradle's 512 MB default worker heap is too small for PackageBoundaryTest, which
    // holds every main class in ArchUnit's graph (without this it fails with "Java heap space"), on
    // top of up to forkEvery other classes in the same JVM. The integration tier has no such test.
    maxHeapSize = "1536m"

    sourceTreesReadByTests.forEach { (property, path) ->
        inputs
            .dir(path)
            .withPropertyName(property)
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
    sourceFilesReadByTests.forEach { (property, path) ->
        inputs
            .file(path)
            .withPropertyName(property)
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }

    // StartScriptTelemetryTest runs the generated Unix start script, the launcher a Homebrew
    // user runs, to check which OpenTelemetry exporter settings it hands the JVM.
    val startScript = layout.buildDirectory.file("scripts/easy-db-lab")
    dependsOn(tasks.named("startScripts"))
    inputs
        .file(startScript)
        .withPropertyName("unixStartScript")
        .withPathSensitivity(PathSensitivity.NONE)
    systemProperty(
        "easydblab.startScript",
        startScript
            .get()
            .asFile.absolutePath,
    )
}

// The Pyroscope Java agent at the pinned version, resolved from Maven Central through the Gradle
// cache, for PyroscopeAgentReplayIntegrationTest. Not transitive: the agent jar is self-contained.
val pyroscopeAgentConfig: Configuration =
    configurations.create("pyroscopeAgentConfig") {
        isCanBeConsumed = false
        isCanBeResolved = true
        isTransitive = false
    }

val pyroscopeAgentVersion: String =
    libs.versions.pyroscope.agent
        .get()

dependencies {
    pyroscopeAgentConfig(libs.pyroscope.agent)
}

// The account compactor's integration test runs the real lease agent jar in containers.
tasks.named<Test>("integrationTest") {
    dependsOn(copyCompactorLeaseAgent)
    val leaseJar = layout.buildDirectory.file("compactor-lease-agent/compactor-lease.jar")
    inputs.file(leaseJar).withPropertyName("compactorLeaseJar").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("easydblab.test.compactorLeaseJar", leaseJar.get().asFile.absolutePath)
    val pyroscopeAgent = pyroscopeAgentConfig.elements.map { it.single().asFile.absolutePath }
    inputs
        .files(pyroscopeAgentConfig)
        .withPropertyName("pyroscopeAgentJar")
        .withPathSensitivity(PathSensitivity.NONE)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Deasydblab.test.pyroscopeAgentJar=${pyroscopeAgent.get()}") })
    systemProperty("easydblab.test.pyroscopeAgentVersion", pyroscopeAgentVersion)
    // DistributionSmokeTest unpacks the packaged archive and runs its start script.
    val distArchive = tasks.distTar.flatMap { it.archiveFile }
    inputs.file(distArchive).withPropertyName("distTar").withPathSensitivity(PathSensitivity.NONE)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Deasydblab.test.distTar=${distArchive.get().asFile.absolutePath}") })
}

// Each module's `checkRunsIntegrationTests` (convention plugin) proves its `check` reaches its own
// `integrationTest`. This task makes sure every module has one, so a module that skips the
// convention plugin, and so the integration tier, fails root's `check` by name. `check` runs it.
registerEveryModuleChecksIntegrationTests()

// `check` runs both tiers in every module (the convention plugin), and the script tests here.
// `./gradlew test` stays unit-only (fast, no Docker).
tasks.named("check") {
    // Pure-bash tiers: no Docker, no network, seconds to run.
    dependsOn("testScripts")
    // An included build's tasks are not part of this build's `check`: lint the convention plugins
    // and run their guard tests here.
    dependsOn(gradle.includedBuild("build-logic").task(":ktlintCheck"))
    dependsOn(gradle.includedBuild("build-logic").task(":test"))
}

// Every Docker-free shell-script test, in one task so CI (pr-checks.yml) and `check` run the same
// set. Needs bash, dash, jq and mikefarah's Go yq on PATH. The Docker-backed script tests
// (testPacker, testAxonSudoers, testFluentBitFilter) are deliberately not here.
tasks.register("testScripts") {
    group = "Verification"
    description = "Run every Docker-free shell script unit test"
    dependsOn(
        "testProfilingReconcile",
        "testExportWorkloadMetrics",
        "testStateJsonReaders",
        "testSetPolicies",
        "testCassandraScripts",
        "testCassandraBuildPlan",
        "testCassandraResolveRef",
        "testKitShellLib",
        "testClickhouseBenchmarkReport",
        "testClickhouseBenchmarkStart",
        "testClickhouseBenchmarkPrepare",
        "testClickhouseBenchmarkStop",
        "testSysbenchStartScript",
        "testSysbenchPrepareScript",
        "testSysbenchStopScript",
        "testPyroscopeKitLabels",
        "testPrestoTrinoScripts",
        "testBaseJdkInstall",
        "testBaseChronyPoll",
        "testBaseNoAutoUpgrades",
        "testBasePrimaryEniNetwork",
        "testCompactorGate",
        "testSetupInstanceDataDisk",
        "testSetupInstanceTuning",
        "testEdlNodeTuning",
        "testTrinoLoadtestDriver",
        "testTrinoLoadtestStartScript",
        "testTrinoLoadtestStopScript",
        "testCqliteFlightDetectMultidisk",
        "testCqliteFlightStartScript",
        "testCqliteFlightStopScript",
        "testTemporalRenderValues",
    )
}

// A script test that runs Docker. It holds the build's one Docker lock, like every integration
// tier, so none of them runs while another module's containers do. Register every Docker-backed
// script test with this, never with tasks.register<Exec>.
val dockerTests = dockerTestService()

fun dockerExec(
    name: String,
    configure: Exec.() -> Unit,
): TaskProvider<Exec> =
    tasks.register<Exec>(name) {
        usesService(dockerTests)
        configure()
    }

// Unit-test the account compactor's gate: no start while the lease is not valid, SIGTERM then
// SIGKILL when it lapses, a new start after an exit, SIGTERM passed on. A fake compactor and the
// real clock; every applet the gate needs is stubbed and PATH points nowhere, as in the distroless
// images. Runs under every POSIX shell found.
tasks.register<Exec>("testCompactorGate") {
    group = "Verification"
    description = "Unit-test the account compactor's gate script"
    workingDir = file(".")
    commandLine = listOf("bash", "src/test/shell/compactor-gate.test.sh")
}

// The same gate cases under the static busybox:1.37.0-musl sh the pod runs the gate with. Needs
// Docker, so, like the other Docker-backed script tests, it is not part of testScripts.
dockerExec("testCompactorGateBusybox") {
    group = "Verification"
    description = "Run the account compactor's gate cases under busybox sh in Docker"
    workingDir = file(".")
    commandLine = listOf("bash", "src/test/shell/compactor-gate-busybox.test.sh")
}

// Unit-test the base AMI's chrony change: every Amazon Time Sync source polls every 8 s, other
// lines are left alone, and a config with no Time Sync source fails the bake. sudo is stubbed.
tasks.register<Exec>("testBaseChronyPoll") {
    group = "Verification"
    description = "Unit-test the base AMI chrony poll script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/base/install/configure_chrony_poll.test.sh")
}

// Unit-test the base AMI's disable step and its check that the apt timers and unattended-upgrades are
// masked, periodic upgrades are 0, needrestart only lists and snap refresh is held. The host tools
// are stubbed.
tasks.register<Exec>("testBaseNoAutoUpgrades") {
    group = "Verification"
    description = "Unit-test the base AMI no-auto-upgrades disable and verify scripts"
    workingDir = file(".")
    commandLine =
        listOf(
            "bash",
            "-c",
            "bash packer/base/install/verify_no_auto_upgrades.test.sh && " +
                "bash packer/base/install/disable_unattended_upgrades.test.sh",
        )
}

// Unit-test the base AMI's primary ENI boot script: the 05 networkd file matches the IMDS primary
// MAC from cloud-init's instance data, and every bad input fails with one line and no 05 file.
tasks.register<Exec>("testBasePrimaryEniNetwork") {
    group = "Verification"
    description = "Unit-test the base AMI primary ENI networkd boot script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/base/install/edl-primary-eni-network.test.sh")
}

// Unit-test setup_instance.sh's data disk handling: an unused non-root disk under any device name
// is mounted at /mnt/db1, and no disk, a failed mount or a mount on the root volume fails setup.
// The disk and mount tools are stubbed; yq is the real one.
tasks.register<Exec>("testSetupInstanceDataDisk") {
    group = "Verification"
    description = "Unit-test the data disk handling of setup_instance.sh"
    workingDir = file(".")
    commandLine = listOf("bash", "src/test/shell/setup-instance-data-disk.test.sh")
}

// Unit-test the OS tuning step of setup_instance.sh: every packaged node-tuning file installed
// where the system reads it, the old files removed, swap kept off, and a failure when the files
// are missing or a setting did not take. The system tools are stubbed.
tasks.register<Exec>("testSetupInstanceTuning") {
    group = "Verification"
    description = "Unit-test the OS tuning step of setup_instance.sh"
    workingDir = file(".")
    commandLine = listOf("bash", "src/test/shell/setup-instance-tuning.test.sh")
}

// Unit-test edl-node-tuning, under dash as on the nodes: the RPS mask and flow counts, the CPU
// governor and idle states or a logged skip, and verify naming each setting that does not match.
// Runs against a fake /sys and /proc.
tasks.register<Exec>("testEdlNodeTuning") {
    group = "Verification"
    description = "Unit-test the edl-node-tuning node script"
    workingDir = file(".")
    commandLine = listOf("bash", "src/test/shell/edl-node-tuning.test.sh")
}

// Unit-test the base AMI's JDK install: every supported JDK (8, 11, 17, 21, 25) and its debug
// symbols, with Java 11 as the default. sudo, apt-get and update-java-alternatives are stubbed.
tasks.register<Exec>("testBaseJdkInstall") {
    group = "Verification"
    description = "Unit-test the base AMI JDK install script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/base/install/install_jdks.test.sh")
}

// Unit-test the Pyroscope labels the presto and trino start scripts put on their profiles: the
// cluster label from cluster-config, not the bare cluster name. kubectl and helm are stubbed.
tasks.register<Exec>("testPyroscopeKitLabels") {
    group = "Verification"
    description = "Unit-test the Pyroscope labels of the presto and trino kit start scripts"
    workingDir = file(".")
    commandLine = listOf("bash", "src/test/shell/pyroscope-kit-labels.test.sh")
}

// Unit-test the presto and trino kit scripts, which share their steps through edl-kit-lib.sh: the
// pinned chart version, the catalogs, the coordinator pod replacement, the hostPort patch, stop and
// uninstall. helm and kubectl are stubbed.
tasks.register<Exec>("testPrestoTrinoScripts") {
    group = "Verification"
    description = "Unit-test the presto and trino kit scripts"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/presto-trino-scripts.test.sh")
}

// Unit-test the shared kit shell library (configuration/edl-kit-lib.sh): app-node check, pod
// overrides, labelled ConfigMaps, the pod waits, log following and the gauge push. kubectl, curl,
// date and sleep are stubbed. Like every kit script test, it also runs under /bin/bash when that is
// bash 3.x (run-with-bashes.sh), because kit scripts run under the macOS bash 3.2.
tasks.register<Exec>("testKitShellLib") {
    group = "Verification"
    description = "Unit-test the shared kit shell library"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/kit-lib.test.sh")
}

// Unit-test the clickhouse-benchmark kit's report parser against reports captured from real runs.
tasks.register<Exec>("testClickhouseBenchmarkReport") {
    group = "Verification"
    description = "Unit-test the clickhouse-benchmark kit report parser"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/clickhouse-benchmark-report.test.sh")
}

// Unit-test the clickhouse-benchmark kit's start script, its arg checks and the pod-side runner.
// kubectl, curl, date, sleep and clickhouse-benchmark are stubbed.
tasks.register<Exec>("testClickhouseBenchmarkStart") {
    group = "Verification"
    description = "Unit-test the clickhouse-benchmark kit start script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/clickhouse-benchmark-start.test.sh")
}

// Unit-test the clickhouse-benchmark kit's prepare script and the pod-side loader. kubectl, curl,
// date, sleep and clickhouse-client are stubbed.
tasks.register<Exec>("testClickhouseBenchmarkPrepare") {
    group = "Verification"
    description = "Unit-test the clickhouse-benchmark kit prepare script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/clickhouse-benchmark-prepare.test.sh")
}

// Unit-test the clickhouse-benchmark kit's stop script: it deletes only the instance's pods and
// ConfigMaps. kubectl is stubbed.
tasks.register<Exec>("testClickhouseBenchmarkStop") {
    group = "Verification"
    description = "Unit-test the clickhouse-benchmark kit stop script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/clickhouse-benchmark-stop.test.sh")
}

// Unit-test the temporal kit's values renderer: which store fragment fills the persistence and the
// visibility store for each set of kit-ref vars, the store names, the contact-point trim and the
// failures that stop a start before helm runs.
tasks.register<Exec>("testTemporalRenderValues") {
    group = "Verification"
    description = "Unit-test the temporal kit's values renderer"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/temporal-render-values.test.sh")
}

// The same renderer cases under bash 3.2, the macOS bash that kit scripts can run under. CI and the
// test servers have bash 5 only, so this runs them in the bash:3.2 image. Needs Docker, so it is
// not part of testScripts. It stays until #1396 runs every kit shell test under bash 3.2 in CI.
dockerExec("testTemporalRenderValuesBash32") {
    group = "Verification"
    description = "Run the temporal kit's values renderer cases under bash 3.2 in Docker"
    workingDir = file(".")
    commandLine =
        listOf(
            "docker",
            "run",
            "--rm",
            "-v",
            "${projectDir.absolutePath}:/src:ro",
            "-w",
            "/src",
            "bash:3.2",
            "bash",
            "src/test/shell/temporal-render-values.test.sh",
        )
}

// Unit-test the sysbench kit's start script: it pushes its figures as OTLP JSON to the collector,
// which labels them with the cluster and sends them to Mimir. kubectl and curl are stubbed.
tasks.register<Exec>("testSysbenchStartScript") {
    group = "Verification"
    description = "Unit-test the sysbench kit start script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/sysbench-start.test.sh")
}

// Unit-test the sysbench kit's prepare script: its createdb, cleanup and prepare pods run on an app
// node, a pod that ends at once does not make it wait, and a failed pod fails it. kubectl is stubbed.
tasks.register<Exec>("testSysbenchPrepareScript") {
    group = "Verification"
    description = "Unit-test the sysbench kit prepare script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/sysbench-prepare.test.sh")
}

// Unit-test the sysbench kit's stop script: it finishes and removes its cleanup pod when the target
// database is already gone. kubectl is stubbed.
tasks.register<Exec>("testSysbenchStopScript") {
    group = "Verification"
    description = "Unit-test the sysbench kit stop script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/sysbench-stop.test.sh")
}

// Unit-test the trino-loadtest kit's start script: its driver pod runs on an app node and its
// interval figures go to the collector as OTLP JSON gauges. kubectl and curl are stubbed.
tasks.register<Exec>("testTrinoLoadtestStartScript") {
    group = "Verification"
    description = "Unit-test the trino-loadtest kit start script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/trino-loadtest-start.test.sh")
}

// Unit-test the trino-loadtest kit's stop script: it deletes only this instance's pods and
// ConfigMaps, by label. kubectl is stubbed.
tasks.register<Exec>("testTrinoLoadtestStopScript") {
    group = "Verification"
    description = "Unit-test the trino-loadtest kit stop script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/trino-loadtest-stop.test.sh")
}

// Unit-test the cqlite-flight kit's detect-multidisk init-container script against fake data roots:
// the verified single disk, the multi-disk warning and the cannot-verify warning, with doubled
// slashes and symlinked disks, and the --data-gid access check that fails the pod. Runs under dash
// when installed, as the image's /bin/sh is POSIX sh.
tasks.register<Exec>("testCqliteFlightDetectMultidisk") {
    group = "Verification"
    description = "Unit-test the cqlite-flight detect-multidisk script"
    workingDir = file(".")
    commandLine = listOf("bash", "src/test/shell/cqlite-flight-detect-multidisk.test.sh")
}

// Unit-test the cqlite-flight kit start script: a failed rollout fails with the host-path hint and the
// multi-disk note, a healthy one prints neither. kubectl is stubbed; no cluster. Runs under bash 5 and /bin/bash 3.2.
tasks.register<Exec>("testCqliteFlightStartScript") {
    group = "Verification"
    description = "Unit-test the cqlite-flight kit start script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/cqlite-flight-start.test.sh")
}

// Unit-test the cqlite-flight kit stop script: it deletes by the kit and role labels. kubectl is
// stubbed; no cluster. Runs under bash 5 and /bin/bash 3.2.
tasks.register<Exec>("testCqliteFlightStopScript") {
    group = "Verification"
    description = "Unit-test the cqlite-flight kit stop script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "src/test/shell/cqlite-flight-stop.test.sh")
}

// Unit-test bin/export-workload-metrics: it must export only series live in its window, from Mimir,
// in the cluster's tenant. curl is stubbed; no cluster, no network.
tasks.register<Exec>("testExportWorkloadMetrics") {
    group = "Verification"
    description = "Unit-test the export-workload-metrics catalog script"
    workingDir = file(".")
    commandLine = listOf("bash", "bin/export-workload-metrics.test.sh")
}

// Unit-test bin/state-json.sh, the state.json readers the bin/ scripts source, on the 4b golden
// fixtures that ClusterStateGoldenTest pins to what the Kotlin code saves. No cluster, no network.
tasks.register<Exec>("testStateJsonReaders") {
    group = "Verification"
    description = "Unit-test the state.json readers of the bin/ scripts"
    workingDir = file(".")
    commandLine = listOf("bash", "bin/state-json.test.sh")
}

// Unit-test bin/set-policies: a failed attach shows the AWS error and fails the run, an attached
// policy is not attached again, and success is reported only once all five policies are attached.
// aws and easy-db-lab are stubbed. Runs under /bin/bash too when that is bash 3.x (macOS).
tasks.register<Exec>("testSetPolicies") {
    group = "Verification"
    description = "Unit-test the set-policies IAM script"
    workingDir = file(".")
    commandLine = listOf("sh", "src/test/shell/run-with-bashes.sh", "bin/set-policies.test.sh")
}

// Packer testing tasks
dockerExec("testPackerBase") {
    group = "Verification"
    description = "Test base packer provisioning scripts using Docker"
    workingDir = file("packer")
    commandLine = listOf("docker", "compose", "up", "--force-recreate", "--remove-orphans", "--exit-code-from", "test-base", "test-base")
}

dockerExec("testPackerCassandra") {
    group = "Verification"
    description = "Test Cassandra packer provisioning scripts using Docker"
    workingDir = file("packer")
    commandLine =
        listOf("docker", "compose", "up", "--force-recreate", "--remove-orphans", "--exit-code-from", "test-cassandra", "test-cassandra")
}

// (Re)build the packer test image from packer/Dockerfile. Layer caching makes this cheap when
// nothing changed, and it keeps a stale image (an older Ubuntu, classic sudo) from standing in for
// the AMI's sudo-rs.
dockerExec("buildPackerTestImage") {
    group = "Verification"
    description = "Build the Docker image the packer script tests run in"
    workingDir = file("packer")
    commandLine = listOf("docker", "build", "-q", "-t", "easy-db-lab-packer-test", ".")
}

// Check the baked /etc/sudoers.d/axonops against the AMI's own visudo (sudo-rs on Ubuntu 26.04,
// which rejects wildcard arguments). Runs in the packer test image; no network.
dockerExec("testAxonSudoers") {
    group = "Verification"
    description = "Validate the axonops sudoers rules with the image's visudo"
    dependsOn("buildPackerTestImage")
    workingDir = file("packer")
    commandLine =
        listOf(
            "docker",
            "run",
            "--rm",
            "-v",
            "${file("packer").absolutePath}:/packer:ro",
            "--user",
            "ubuntu",
            "easy-db-lab-packer-test",
            "bash",
            "/packer/cassandra/install/install_axon.test.sh",
        )
}

// Unit-test the Fluent Bit journald filter's drop rule: Cassandra's logback lines are duplicates of
// what the OTel agent already delivers, while its non-logback output (JVM crash, OOM, pre-logback)
// reaches Loki only through the journal. Runs Lua in Docker; no cluster, no Fluent Bit.
dockerExec("testFluentBitFilter") {
    group = "Verification"
    description = "Unit-test the Fluent Bit journald Lua filter"
    workingDir = file(".")
    commandLine =
        listOf(
            "docker",
            "run",
            "--rm",
            "-v",
            "$projectDir:/w:ro",
            "-w",
            "/w",
            "nickblah/lua:5.4-alpine",
            "lua",
            "src/main/resources/com/rustyrazorblade/easydblab/configuration/otel/fluent-bit-severity-mapper.test.lua",
        )
}

tasks.register("testPacker") {
    group = "Verification"
    description = "Run all packer provisioning tests"
    dependsOn("testPackerBase", "testPackerCassandra", "testAxonSudoers")
}

// Unit-test the pure build-plan logic behind the build-cassandra-ref workflow
// (version -> JDK / ant flags / base image / tags). No Docker, no network.
tasks.register<Exec>("testCassandraBuildPlan") {
    group = "Verification"
    description = "Unit-test the build-cassandra-ref build-plan resolution logic"
    workingDir = file(".")
    commandLine = listOf("bash", ".github/cassandra-image/resolve-build-plan.test.sh")
}

// Unit-test the ref-resolution logic behind the build-cassandra-ref workflow
// (ls-remote / raw-SHA fallback / fail-fast naming the bad ref). The network
// call is stubbed; no Docker, no real ls-remote.
tasks.register<Exec>("testCassandraResolveRef") {
    group = "Verification"
    description = "Unit-test the build-cassandra-ref ref-resolution logic"
    workingDir = file(".")
    commandLine = listOf("bash", ".github/cassandra-image/resolve-ref.test.sh")
}

// Unit-test install-cassandra-version's decisions (argument handling, already-installed no-op,
// source-build guards, JDK selection). sudo/curl/git/dpkg are stubbed; no Docker, no network.
tasks.register<Exec>("testCassandraInstallScript") {
    group = "Verification"
    description = "Unit-test the install-cassandra-version script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/cassandra/bin/install-cassandra-version.test.sh")
}

// Unit-test the bake-time db-node setup in install_cassandra.sh, with sudo and the tools stubbed:
// it runs the one-time setup and installs no Cassandra version.
tasks.register<Exec>("testCassandraInstallLoop") {
    group = "Verification"
    description = "Unit-test the bake-time db-node setup (no version is installed)"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/cassandra/install/install_cassandra.test.sh")
}

// Unit-test use-cassandra's guard against selecting a version the node never installed.
tasks.register<Exec>("testCassandraUseScript") {
    group = "Verification"
    description = "Unit-test the use-cassandra script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/cassandra/bin/use-cassandra.test.sh")
}

// Unit-test wait-for-up-normal: it fails fast when Cassandra dies and at a deadline when it never
// reaches NORMAL.  cassandra-pid, ss, sjk-mx, systemctl, sleep and the clock are stubbed.
tasks.register<Exec>("testCassandraWaitScript") {
    group = "Verification"
    description = "Unit-test the wait-for-up-normal script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/cassandra/bin/wait-for-up-normal.test.sh")
}

// Unit-test sjk-gc: it picks the JMX connection from the JDK and runs sjk once, so a stream ended
// with Ctrl-C does not start a second session.
tasks.register<Exec>("testCassandraSjkGc") {
    group = "Verification"
    description = "Unit-test the sjk-gc script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/cassandra/bin/sjk-gc.test.sh")
}

// Unit-test install-axonops-agent, which `cassandra start` runs on each node to install the AxonOps
// agent for its release and JDK: the exit-3 refusal with the shipped list, the no-op when
// installed, and the download cache keyed by the package version. apt, aws and dpkg-deb are stubbed.
tasks.register<Exec>("testCassandraAxonOpsAgentScript") {
    group = "Verification"
    description = "Unit-test the install-axonops-agent script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/cassandra/bin/install-axonops-agent.test.sh")
}

// Unit-test the agent library cassandra.in.sh sources on every Cassandra start: deriving X.Y from
// the release jar name, mapping a release and JDK to the AxonOps agent, the shipped agent list,
// and the -javaagent option for the agent the CLI chose. Also parses cassandra.in.sh under dash,
// which is the shell Cassandra actually sources it with. Pure functions; no Docker, no network.
tasks.register<Exec>("testCassandraAgentSelection") {
    group = "Verification"
    description = "Unit-test Cassandra version derivation and agent selection"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/cassandra/lib/edl-cassandra-agents.test.sh")
}

// Unit-test cached_fetch, which every provisioning script and install-cassandra-version routes
// downloads through. Covers the s3:// dispatch (curl has no s3 protocol, and an object already in
// the account bucket must not be copied into the download cache), plus cache hit, cache miss and
// no-bucket-configured. aws and curl are stubbed; no network, no credentials, no node.
tasks.register<Exec>("testCacheLib") {
    group = "Verification"
    description = "Unit-test the S3-backed download cache helper"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/base/install/edl-cache-lib.test.sh")
}

tasks.register("testCassandraScripts") {
    group = "Verification"
    description = "Run all Cassandra shell script unit tests"
    dependsOn(
        "testCassandraInstallScript",
        "testCassandraInstallLoop",
        "testCassandraUseScript",
        "testCassandraWaitScript",
        "testCassandraSjkGc",
        "testCassandraAgentSelection",
        "testCassandraAxonOpsAgentScript",
        "testCacheLib",
    )
}

// Unit-test the node-resident profiling reconciler (decision table, chunk shipping, retention).
// `asprof`, `cassandra-pid` and `curl` are stubbed and the clock is injected, so there is no
// Docker, no network, and no real JVM.
tasks.register<Exec>("testProfilingReconcile") {
    group = "Verification"
    description = "Unit-test the edl-profiling-reconcile node script"
    workingDir = file(".")
    commandLine = listOf("bash", "packer/cassandra/bin/edl-profiling-reconcile.test.sh")
}

// Unit-test the trino-loadtest kit's driver.py pure logic (argument-error
// contract, percentile math, cumulative-stats separation, interval-line
// format). The driver imports `trino` lazily, so the stdlib `unittest` runner
// exercises every function under test with no third-party package and no
// cluster. The tests live OUTSIDE the shipped kit resource dir (the kit ships
// driver.py only), so this task points the runner at src/test/python.
tasks.register<Exec>("testTrinoLoadtestDriver") {
    group = "Verification"
    description = "Unit-test the trino-loadtest kit driver.py pure logic"
    workingDir = file(".")
    // Fails, not skips, without python3: check is the gate, and a skipped driver test passes it.
    // Bound at configuration time, so the action reaches no script object (configuration cache).
    val searchPath = System.getenv("PATH").orEmpty()
    doFirst {
        val found =
            searchPath
                .split(File.pathSeparator)
                .any { File(it, "python3").canExecute() }
        if (!found) {
            throw GradleException("testTrinoLoadtestDriver needs python3 on PATH; install Python 3 and run it again")
        }
    }
    commandLine =
        listOf(
            "python3",
            "-m",
            "unittest",
            "discover",
            "-s",
            "src/test/python/trino-loadtest",
            "-p",
            "test_*.py",
        )
}

dockerExec("testPackerScript") {
    group = "Verification"
    description = "Test a specific packer script (use -Pscript=path/to/script.sh)"
    workingDir = file("packer")
    // Read -Pscript as a Gradle property provider. Looking it up with project.findProperty at
    // execution time does not see the -P value (it resolved to the literal "false"), so the
    // script was always "packer/false".
    val scriptPath = providers.gradleProperty("script")
    executable = "./test-script.sh"
    argumentProviders.add(
        CommandLineArgumentProvider {
            listOf(
                scriptPath.orNull
                    ?: throw GradleException("Please specify script path with -Pscript=path/to/script.sh"),
            )
        },
    )
}

// Script tests are Exec tasks, which write no JUnit XML, so a failing one never reached the
// spec-flow-failures artifact pr-checks.yml builds from **/build/test-results/**/*.xml. Each one
// now records its outcome as a one-testcase report, id `scripts.<task>` (rerun it with
// `./gradlew <task>`), and then fails the build exactly as before.
tasks.withType<Exec>().matching { it.name.startsWith("test") }.configureEach {
    val taskName = name
    val report = layout.buildDirectory.file("test-results/scripts/TEST-scripts.$taskName.xml")
    isIgnoreExitValue = true
    doLast {
        val exitCode = executionResult.get().exitValue
        val outcome =
            if (exitCode == 0) {
                ""
            } else {
                "<failure message=\"$taskName exited with code $exitCode\"/>"
            }
        val failures = if (exitCode == 0) 0 else 1
        report.get().asFile.apply {
            parentFile.mkdirs()
            writeText(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite name="scripts.$taskName" tests="1" failures="$failures" errors="0" skipped="0">
                  <testcase classname="scripts" name="$taskName">$outcome</testcase>
                </testsuite>
                """.trimIndent() + "\n",
            )
        }
        if (exitCode != 0) {
            throw GradleException("$taskName failed with exit code $exitCode")
        }
    }
}

tasks.register("buildAll") {
    group = "Publish"
//    dependsOn("buildDeb")
//    dependsOn("buildRpm")
    dependsOn(tasks.named("distTar"))
}

distributions {
    main {
        // Include the "packer" directory in the distribution
        contents {
            from("packer") {
                into("packer")
            }
            // The OTel agent goes in lib/ beside the application jars, so an install that keeps
            // only bin/ and lib/ still has the jar the start script loads with -javaagent. The
            // start script names each classpath jar, so the agent is not on the classpath.
            from(copyOtelAgent) {
                into("lib")
            }
            // The account compactor's lease agent, which `up` uploads to the control node.
            from(copyCompactorLeaseAgent) {
                into("agents")
            }
        }
    }
}

tasks.distTar {
    compression = Compression.GZIP
    archiveExtension.set("tar.gz")
}

// The OTel agent reaches install/easy-db-lab/lib through the `main` distribution's contents
// above (`from(copyOtelAgent) { into("lib") }`), which installDist syncs.
tasks.named("installDist") {
    dependsOn(tasks.named("shadowJar"), copyOtelAgent, copyCompactorLeaseAgent)
}

tasks.assemble {
    mustRunAfter(tasks.clean)
}

// Root's Kover report aggregates every other module's coverage. Each module verifies its own
// floor; root's floor applies to the aggregate (measured at 90.6% of lines and 67.7% of branches).
// Every other module is aggregated, so a new module cannot be left out; one that does not apply
// the convention plugin (and so Kover) already fails everyModuleChecksIntegrationTests. A parent
// that only groups nested modules has no build script and is not a module (buildModules).
dependencies {
    buildModules().filter { it != project }.forEach { kover(it) }
}

moduleCoverage {
    lineFloor.set(88)
    branchFloor.set(65)
}

// Jib container image configuration
jib {
    from {
        // Pull the base image from the AWS ECR Public mirror, not Docker Hub.
        // Docker Hub 401s anonymous manifest requests from shared CI runners.
        // jib then retries with whatever is in ~/.docker/config.json, which on
        // the publish workflow is the ghcr.io credential, and Docker Hub
        // rejects that too. The mirror allows anonymous pulls.
        image = "public.ecr.aws/docker/library/eclipse-temurin:21-jre"
    }
    to {
        val imageTag = System.getProperty("jib.to.image.tag") ?: "latest"
        image = "ghcr.io/rustyrazorblade/easy-db-lab:$imageTag"
        tags = System.getProperty("jib.to.tags")?.split(",")?.toSet() ?: emptySet()
        auth {
            username = System.getenv("GITHUB_ACTOR") ?: ""
            password = System.getenv("GITHUB_TOKEN") ?: ""
        }
    }
    container {
        mainClass = "com.rustyrazorblade.easydblab.MainKt"
        appRoot = "/app"
        jvmFlags =
            listOf(
                // CDS off: see applicationDefaultJvmArgs. The agent would trigger the same warning.
                "-Xshare:off",
                "-javaagent:/agents/opentelemetry-javaagent.jar",
                "-Deasydblab.ami.name=rustyrazorblade/images/easy-db-lab-cassandra-amd64-$version",
                "-Deasydblab.version=$version",
                "-Deasydblab.apphome=/app",
                // The agents are under /agents in the image, not under the app home.
                "-Deasydblab.agentsdir=/agents",
                "-Xmx2048M",
            )
        environment =
            mapOf(
                "JAVA_TOOL_OPTIONS" to "-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0",
            )
        extraDirectories {
            paths {
                path {
                    setFrom(file("packer"))
                    into = "/app/packer"
                }
                path {
                    setFrom("${project.layout.buildDirectory.get()}/otel-agent")
                    into = "/agents"
                }
                path {
                    setFrom("${project.layout.buildDirectory.get()}/compactor-lease-agent")
                    into = "/agents"
                }
            }
        }
        creationTime = "USE_CURRENT_TIMESTAMP"
        filesModificationTime = "EPOCH_PLUS_SECOND"
        format = com.google.cloud.tools.jib.api.buildplan.ImageFormat.OCI
        labels.set(
            mapOf(
                "org.opencontainers.image.source" to "https://github.com/rustyrazorblade/easy-db-lab",
                "org.opencontainers.image.description" to "Tool to create Cassandra lab environments in AWS",
                "org.opencontainers.image.licenses" to "Apache-2.0",
                "org.opencontainers.image.version" to version.toString(),
                "com.rustyrazorblade.easy-db-lab.requires-docker" to "true",
            ),
        )
    }
}

// Jib doesn't fully support configuration cache yet
tasks.named("jib") {
    dependsOn(copyOtelAgent, copyCompactorLeaseAgent)
    notCompatibleWithConfigurationCache("Jib plugin doesn't fully support configuration cache yet")
}

tasks.named("jibDockerBuild") {
    dependsOn(copyOtelAgent, copyCompactorLeaseAgent)
    notCompatibleWithConfigurationCache("Jib plugin doesn't fully support configuration cache yet")
}
