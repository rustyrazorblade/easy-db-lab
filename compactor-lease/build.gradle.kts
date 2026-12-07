import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

// The account compactor's lease agent and the conditional-write port it is built on.
//
// This module has no dependency on the root module. It ships as a shadow jar,
// `agents/compactor-lease.jar` in the distribution and `/agents` in the Jib image, which a stock
// JRE image runs in the `lease` container of the `account-compactor` pod. The root module uses
// the same classes: `target-aws`'s `services.aws.S3CompactorLeaseSource` reads the lease with
// `S3ConditionalObjects`, and `CompactorLeaseReader` parses the result with `LeaseRecord` for
// `observability compactor status`. The in-memory adapter and the shared contract tests are test
// fixtures, so the root module's tests run them too.
//
// The JVM target, warnings-as-errors, both test tiers, ktlint, detekt and Kover come from the
// `easydblab.kotlin-module` convention plugin (build-logic/).
plugins {
    `java-test-fixtures`
    id("easydblab.kotlin-module")
    id("easydblab.kotlin-serialization")
    id("com.gradleup.shadow")
}

dependencies {
    implementation(libs.bundles.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.awssdk.s3)

    testFixturesImplementation(libs.junit.jupiter.all)
    testFixturesImplementation(libs.assertj.core)

    testImplementation(libs.bundles.testing)
}

// The module's own tests only; the LocalStack contract run in the root module is not counted here.
// Measured at 93.0% of lines and 85.4% of branches.
moduleCoverage {
    lineFloor.set(90)
    branchFloor.set(82)
}

tasks.named<ShadowJar>("shadowJar") {
    archiveFileName.set("compactor-lease.jar")
    mergeServiceFiles()
    manifest {
        attributes("Main-Class" to "com.rustyrazorblade.easydblab.compactorlease.LeaseAgentMainKt")
    }
}
