// The AWS deployment target: the EC2, AMI, VPC, IAM, S3, EMR, OpenSearch and SSM adapters
// (`providers/aws`, `services/aws`, `services/bringup/aws`), the AWS Koin modules, the AWS profile
// destination and init settings, the AWS constants (`common/AwsConstants`), the IAM policy and SSM
// resources, and the EMR bootstrap resource.
//
// It is the only module, with the lease agent's S3 adapter in `compactor-lease`, that holds the
// AWS SDK. It depends on `:target-api` and `compactor-lease` only, never on the root module, so a
// second cloud's module can build on `:target-api` without it. The root module depends on it with
// `implementation` until root goes `runtimeOnly` on every target module (#1307).
//
// Its test fixtures hold the AWS test helpers for both test tiers: the mocked AWS Koin bindings and
// the stubs over them, in project and plain Kotlin types, so the root module's tests use them
// although root's test classpath holds no AWS SDK. The SDK is `testFixturesImplementation` only, so it
// never reaches a consumer's compile classpath, and a root test that names an SDK type does not compile.
//
// The LocalStack container and the helpers over it (`SharedLocalStack`, `LocalStackS3`) are a second
// feature, `localStackFixtures`, that only an integration tier depends on: a unit test that names
// them does not compile, so the unit tier never starts a container.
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
    api(project(":target-api"))
    implementation(project(":compactor-lease"))

    implementation(libs.bundles.logging)
    implementation(libs.bundles.awssdk)
    implementation(libs.commons.text)

    testFixturesImplementation(libs.bundles.awssdk)
    testFixturesImplementation(libs.mockito.kotlin)
    testFixturesImplementation(testFixtures(project(":target-api")))
    testFixturesImplementation(libs.kaml)

    "localStackFixturesImplementation"(project(":target-api"))
    "localStackFixturesImplementation"(libs.bundles.awssdk)
    "localStackFixturesImplementation"(libs.mockito.kotlin)
    "localStackFixturesImplementation"(libs.testcontainers.localstack)
    "localStackFixturesImplementation"(libs.testcontainers.core)
    "localStackFixturesImplementation"(project(":compactor-lease"))
    "localStackFixturesImplementation"(platform(libs.koin.bom))
    "localStackFixturesImplementation"(libs.bundles.koin)

    testImplementation(libs.bundles.testing)
    testImplementation(libs.bundles.koin.test)
    testImplementation(libs.kotlin.reflect)
    testImplementation(testFixtures(project(":target-api")))
    testImplementation(testFixtures(project(":compactor-lease")))
    // SdkBoundaryTest: the SDK rules, beside their controls, which name SDK types.
    testImplementation(libs.archunit.junit5)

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
// JDK 21 at 82.6% of lines and 67.3% of branches when the module was created; each floor sits just below.
moduleCoverage {
    lineFloor.set(82)
    branchFloor.set(67)
}
