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
// Its test fixtures hold the AWS test helpers: the mocked AWS Koin bindings and the LocalStack
// container with neutral helpers over it, so the root module's tests use them without naming an
// SDK type.
plugins {
    `java-library`
    `java-test-fixtures`
    id("easydblab.kotlin-module")
    id("easydblab.kotlin-serialization")
}

dependencies {
    api(project(":target-api"))
    implementation(project(":compactor-lease"))

    implementation(libs.bundles.logging)
    implementation(libs.bundles.awssdk)
    implementation(libs.commons.text)

    testFixturesImplementation(libs.bundles.awssdk)
    testFixturesImplementation(libs.mockito.kotlin)
    testFixturesImplementation(libs.testcontainers.localstack)
    testFixturesImplementation(libs.testcontainers.core)
    testFixturesImplementation(testFixtures(project(":target-api")))
    testFixturesImplementation(project(":compactor-lease"))
    testFixturesImplementation(libs.kaml)

    testImplementation(libs.bundles.testing)
    testImplementation(libs.bundles.koin.test)
    testImplementation(libs.kotlin.reflect)
    testImplementation(testFixtures(project(":target-api")))
    testImplementation(testFixtures(project(":compactor-lease")))

    "integrationTestImplementation"(libs.bundles.testcontainers)
}

// The module's own tests only; root's tests of these classes are not counted here. Measured on
// JDK 21 at 82.6% of lines and 67.3% of branches when the module was created; each floor sits just below.
moduleCoverage {
    lineFloor.set(82)
    branchFloor.set(67)
}
