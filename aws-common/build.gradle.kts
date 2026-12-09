// The AWS library every AWS-backed target builds on: the profile's AWS credentials and the SDK
// provider for them, the client factory (`AWSClientFactory`), the STS account identity, the AWS
// error handler, the AWS retry policy (`RetryUtil`), the S3 adapter of the object store port
// (`S3ObjectStore`, `S3Uri`), the AWS constants, and the IAM policy catalog with its resources.
//
// It is a library, not a deployment target: it holds no Koin module, and it depends on
// `:target-api` only, never on the root module or a target module. `:target-aws` depends on it with
// `api`, and a later AWS-backed target (EKS) shares it without depending on all of `:target-aws`.
// The SDK is `implementation`, so it never reaches the root module's compile classpath.
//
// Its test fixtures hold `SdkBoundaryRules`, the SDK ArchUnit rules every SDK module runs. A second
// feature, `localStackFixtures`, holds the JVM-wide LocalStack container (`SharedLocalStack`), the
// bucket helpers on it (`LocalStackS3`) and the SDK clients on it (`LocalStackClients`); only an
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

    "localStackFixturesImplementation"(project(":target-api"))
    "localStackFixturesImplementation"(libs.bundles.awssdk)
    "localStackFixturesImplementation"(libs.testcontainers.localstack)
    "localStackFixturesImplementation"(libs.testcontainers.core)

    testImplementation(libs.bundles.testing)
    testImplementation(libs.bundles.koin.test)
    testImplementation(libs.kotlin.reflect)
    testImplementation(testFixtures(project(":target-api")))

    "integrationTestImplementation"(libs.bundles.testcontainers)
    "integrationTestImplementation"(project(path)) {
        capabilities { requireFeature("local-stack-fixtures") }
    }
}

// The module's own tests only; `:target-aws`'s and root's tests of these classes are not counted
// here. Measured on JDK 21 when the module was created; each floor sits just below.
moduleCoverage {
    lineFloor.set(80)
    branchFloor.set(60)
}
