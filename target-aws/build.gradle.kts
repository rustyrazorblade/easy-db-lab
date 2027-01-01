// The AWS deployment target: the EC2, AMI, VPC, IAM, EMR, OpenSearch and SSM adapters
// (`providers/aws`, `services/aws`, `services/bringup/aws`), the AWS Koin modules, the AWS profile
// destination and init settings, the SSM resources, and the EMR bootstrap resource.
//
// It builds on `:aws-common` (the credentials, client factory, STS identity, error handler, S3 object
// store, AWS constants and IAM policies), which it exposes with `api`. With `:aws-common` and the
// lease agent's S3 adapter in `compactor-lease`, it is one of the modules that hold the AWS SDK. It
// depends on `:aws-common` and `compactor-lease` only, never on the root module, so a second cloud's
// module can build on `:target-api` without it. The root module depends on it with
// `implementation` until root goes `runtimeOnly` on every target module (#1307).
//
// Its test fixtures hold the AWS test helpers for both test tiers: the mocked AWS Koin bindings and
// the stubs over them, in project and plain Kotlin types, so the root module's tests use them
// although root's test classpath holds no AWS SDK. The SDK is `testFixturesImplementation` only, so it
// never reaches a consumer's compile classpath, and a root test that names an SDK type does not compile.
//
// The AWS target's helpers on the LocalStack container (`LocalStackAws`) are a second feature,
// `localStackFixtures`, that only an integration tier depends on: a unit test that names them does
// not compile, so the unit tier never starts a container. It exposes `:aws-common`'s own
// `localStackFixtures` (`SharedLocalStack`, `LocalStackS3`, `LocalStackClients`) with `api`.
plugins {
    `java-library`
    `java-test-fixtures`
    id("easydblab.kotlin-module")
    id("easydblab.kotlin-serialization")
}

val localStackFixtures: SourceSet = sourceSets.create("localStackFixtures")

java {
    registerFeature("localStackFixtures") {
        usingSourceSet(localStackFixtures)
    }
}

kotlin.target.compilations.named("localStackFixtures") {
    associateWith(kotlin.target.compilations.getByName("main"))
}

dependencies {
    api(project(":aws-common"))
    implementation(project(":compactor-lease"))

    implementation(libs.bundles.logging)
    implementation(libs.bundles.awssdk)
    implementation(libs.commons.text)

    testFixturesImplementation(libs.bundles.awssdk)
    testFixturesImplementation(libs.mockito.kotlin)
    testFixturesImplementation(testFixtures(project(":target-api")))
    testFixturesImplementation(libs.kaml)

    "localStackFixturesApi"(project(":aws-common")) {
        capabilities { requireFeature("local-stack-fixtures") }
    }
    "localStackFixturesImplementation"(project(":target-api"))
    "localStackFixturesImplementation"(libs.bundles.awssdk)
    "localStackFixturesImplementation"(libs.mockito.kotlin)
    "localStackFixturesImplementation"(platform(libs.koin.bom))
    "localStackFixturesImplementation"(libs.bundles.koin)

    testImplementation(libs.bundles.testing)
    testImplementation(libs.bundles.koin.test)
    testImplementation(libs.kotlin.reflect)
    testImplementation(testFixtures(project(":target-api")))
    testImplementation(testFixtures(project(":compactor-lease")))
    // SdkBoundaryTest: the SDK rules (`SdkBoundaryRules`), whose controls are in :aws-common.
    testImplementation(testFixtures(project(":aws-common")))

    "integrationTestImplementation"(libs.bundles.testcontainers)
    "integrationTestImplementation"(project(path)) {
        capabilities { requireFeature("local-stack-fixtures") }
    }
}

tasks.named<Test>("test") {
    // SdkBoundaryTest holds this module's, target-api's and the lease agent's main classes in
    // ArchUnit's graph, which Gradle's 512 MB default worker heap may not fit.
    maxHeapSize = "1g"
}

// The module's own tests only; root's tests of these classes are not counted here. Measured on
// JDK 21 at 81.9% of lines and 69.1% of branches after the shared AWS code moved to aws-common
// (#1426); each floor sits just below.
moduleCoverage {
    lineFloor.set(81)
    branchFloor.set(69)
}
