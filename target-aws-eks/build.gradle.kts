// The AWS EKS deployment target: clusters run on an EKS cluster in one region of the account the
// credentials reach. It holds the EKS profile destination and location (`configuration/eks`), the
// target plugin listed in its `META-INF/services` file, and the destination part of `profile setup`
// (`services/aws/eks`).
//
// It builds on `:aws-common` (the credentials, client factory, STS identity, account bucket and IAM
// policies), which it exposes with `api`, and depends on nothing else of this build: never on the
// root module or `:target-aws`. Root depends on it with `runtimeOnly`, so a root class that names one
// of its classes does not compile; core finds it only through the target registry.
plugins {
    `java-library`
    id("easydblab.kotlin-module")
    id("easydblab.kotlin-serialization")
}

dependencies {
    api(project(":aws-common"))

    implementation(libs.bundles.logging)
    implementation(libs.bundles.awssdk)
    implementation(libs.awssdk.eks)

    testImplementation(libs.bundles.testing)
    testImplementation(libs.bundles.koin.test)
    testImplementation(libs.kotlin.reflect)
    testImplementation(testFixtures(project(":target-api")))
    // SdkBoundaryTest: the SDK rules (`SdkBoundaryRules`), whose controls are in :aws-common.
    testImplementation(testFixtures(project(":aws-common")))
}

tasks.named<Test>("test") {
    // SdkBoundaryTest holds this module's and its dependencies' main classes in ArchUnit's graph,
    // which Gradle's 512 MB default worker heap may not fit.
    maxHeapSize = "1g"
}

// JDK 21 at 88.7% of lines and 67.9% of branches when the module was added (#1426); each floor
// sits just below.
moduleCoverage {
    lineFloor.set(88)
    branchFloor.set(67)
}
