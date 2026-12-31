// The AWS EKS deployment target: clusters run on an EKS cluster in one region of the account the
// credentials reach. It holds the EKS profile destination, location, init settings, infrastructure
// and events (`configuration/eks`, `events/eks`), the target plugin listed in its
// `META-INF/services` file, the destination part of `profile setup`, and the managed-cluster
// lifecycle adapters `init`, `up`, `status` and `down` run (`services/aws/eks`, with the SDK
// adapters in `providers/aws/eks`).
//
// It builds on `:aws-common` (the credentials, client factory, STS identity, account bucket, IAM
// policies, `ClusterVpc`, `VpcNetworks`, `IamRoleAdmin` and `InstanceTypeReader`), which it exposes
// with `api`, and depends on nothing else of this build: never on the root module or `:target-aws`.
// Root depends on it with `runtimeOnly`, so a root class that names one of its classes does not
// compile; core finds it only through the target registry.
//
// The AWS SDK, with the EKS client only this module uses, is `implementation`, so it never reaches
// root's compile classpath. The integration tier runs the IAM and EC2 adapters on `:aws-common`'s
// shared LocalStack container (`localStackFixtures`); LocalStack Community has no EKS.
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
    testImplementation(libs.junit.jupiter.all)
    testImplementation(testFixtures(project(":target-api")))
    // SdkBoundaryTest: the SDK rules (`SdkBoundaryRules`), whose controls are in :aws-common.
    testImplementation(testFixtures(project(":aws-common")))

    "integrationTestImplementation"(libs.bundles.testcontainers)
    "integrationTestImplementation"(project(":aws-common")) {
        capabilities { requireFeature("local-stack-fixtures") }
    }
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
