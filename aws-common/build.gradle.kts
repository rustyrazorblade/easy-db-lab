// The AWS library every AWS-backed target builds on: the profile's AWS credentials and the SDK
// provider for them, the client factory (`AWSClientFactory`), the STS account identity, the AWS
// error handler, the AWS retry policy (`RetryUtil`), the S3 adapter of the object store port
// (`S3ObjectStore`, `S3Uri`), the AWS constants, and the IAM policy catalog with its resources. It
// also holds the shared AWS building blocks: the VPC port and its EC2 adapter, `ClusterVpc`,
// `VpcNetworks`, `IamRoleAdmin`, `InstanceTypeReader`, the S3 bucket adapter
// (`S3BucketAdminClient`), `AccountBucketCreator` and `AwsCredentialSetup`.
//
// It is a library, not a deployment target: it holds no Koin module, and it depends on
// `:target-api` only, never on the root module or a target module. `:target-aws` and
// `:target-aws-eks` depend on it with `api`, so the EKS target shares it without depending on
// `:target-aws`.
// The SDK is `implementation`, so it never reaches the root module's compile classpath.
//
// Its test fixtures hold `SdkBoundaryRules`, the SDK ArchUnit rules every SDK module runs. A second
// feature, `localStackFixtures`, holds the JVM-wide LocalStack container (`SharedLocalStack`), the
// bucket helpers on it (`LocalStackS3`), the SDK clients on it (`LocalStackClients`) and
// `HostPortForwarderRule`, which every integration tier's `NoHostPortForwarderTest` runs; only an
// integration tier depends on it, so a unit test that names them does not compile.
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

    implementation(libs.bundles.logging)
    implementation(libs.bundles.awssdk)
    implementation(libs.commons.text)

    testFixturesApi(libs.archunit.junit5)

    // The feature is published as its own variant, which does not carry main's dependencies, so
    // the target-api types its classes use (`ObjectStore`) are declared here as well.
    "localStackFixturesImplementation"(project(":target-api"))
    "localStackFixturesImplementation"(libs.bundles.awssdk)
    "localStackFixturesImplementation"(libs.testcontainers.localstack)
    "localStackFixturesImplementation"(libs.testcontainers.core)
    // HostPortForwarderRule, the integration tiers' rule against Testcontainers' host port forwarder.
    "localStackFixturesApi"(libs.archunit.junit5)

    testImplementation(libs.bundles.testing)
    testImplementation(libs.bundles.koin.test)
    testImplementation(libs.kotlin.reflect)
    testImplementation(testFixtures(project(":target-api")))

    "integrationTestImplementation"(libs.bundles.testcontainers)
    // This module's own LocalStack fixtures, for S3ObjectStoreIntegrationTest. A feature of the same
    // project is reached through `project(path)` with the feature's capability.
    "integrationTestImplementation"(project(path)) {
        capabilities { requireFeature("local-stack-fixtures") }
    }
}

// The module's own tests only; `:target-aws`'s and root's tests of these classes are not counted
// here. Measured on JDK 21 after the shared AWS code moved here (#1426): 78.6% lines, 61.5%
// branches; each floor sits just below.
moduleCoverage {
    lineFloor.set(78)
    branchFloor.set(61)
}
