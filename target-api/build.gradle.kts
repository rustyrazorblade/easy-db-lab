// The provider-neutral API every deployment target builds on: the events and the event bus, the
// neutral constants, the kernel and its retry policies, the cluster and profile models with their
// stores, the ports (object store, remote operations, SSH route, Loki query, Spark), the bring-up
// ports, Docker, and the template service.
//
// It has no dependency on the root module and names no cloud provider: `checkModuleContent` fails
// on a provider-named top-level class or package (`moduleContent.providerNeutral`), and on any
// manifest source, which only root ships. Nested names (`Event.Ec2`, `Constants.AWS`) are not
// checked yet; the AWS event domains and constants leave this module in #1058 and #1304.
// The root module and each provider module depend on it.
//
// Its test fixtures hold the neutral test helpers (the in-memory object store, the recording node
// output, the test context and its Koin modules), so the root module's tests and each provider
// module's tests share them.
plugins {
    `java-library`
    `java-test-fixtures`
    id("easydblab.kotlin-module")
    id("easydblab.kotlin-serialization")
}

dependencies {
    implementation(libs.bundles.logging)
    implementation(libs.kaml)
    implementation(libs.commons.text)
    api(libs.kotlinx.serialization.json)
    api(libs.bundles.jackson)
    api(libs.bundles.resilience4j)
    api(libs.bundles.docker)
    api(libs.bundles.sshd)
    api(platform(libs.koin.bom))
    api(libs.bundles.koin)

    testFixturesApi(platform(libs.koin.bom))
    testFixturesApi(libs.bundles.koin.test)
    testFixturesApi(libs.junit.jupiter.all)

    testImplementation(libs.bundles.testing)
    testImplementation(libs.kotlin.reflect)
    testImplementation(libs.archunit.junit5)
}

moduleContent {
    providerNeutral.set(true)
}

// The module's own tests only; root's tests of these classes are not counted here. Measured at
// 50.0% lines and 37.9% branches when the module was created; each floor sits just below.
moduleCoverage {
    lineFloor.set(49)
    branchFloor.set(37)
}
