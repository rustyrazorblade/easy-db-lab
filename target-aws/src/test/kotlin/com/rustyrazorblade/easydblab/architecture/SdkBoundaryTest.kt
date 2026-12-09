package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.architecture.SdkBoundaryRules.ROOT_PACKAGE
import com.tngtech.archunit.core.domain.JavaClasses
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Where the AWS SDK may appear in the main classes on this module's test classpath: this module's,
 * `:aws-common`'s, `:target-api`'s and the lease agent's.
 *
 * The rules are [SdkBoundaryRules], from `:aws-common`'s test fixtures, which also holds their
 * controls. They carry no allowlist. The root module and `:target-api` hold no SDK, so the compiler
 * refuses an SDK type in their code.
 */
class SdkBoundaryTest {
    private val mainClasses: JavaClasses = SdkBoundaryRules.mainClasses()

    @Test
    fun `the scanned set holds every SDK module and no test support`() {
        val names = mainClasses.map { it.name }

        assertThat(names).contains(
            "$ROOT_PACKAGE.providers.aws.AwsClientsModuleKt",
            "$ROOT_PACKAGE.compactorlease.aws.S3ConditionalObjects",
            "$ROOT_PACKAGE.services.bringup.aws.Ec2InstanceFleet",
            "$ROOT_PACKAGE.services.aws.S3ObjectStore",
        )
        assertThat(names).doesNotContain("$ROOT_PACKAGE.AwsSdkStubs", "$ROOT_PACKAGE.SharedLocalStack", SdkBoundaryTest::class.java.name)
    }

    @Test
    fun `no class outside the adapters depends on an SDK type`() {
        SdkBoundaryRules.sdkDependencyRule().check(mainClasses)
    }

    @Test
    fun `no code outside the adapters catches an SDK throwable`() {
        SdkBoundaryRules.sdkCatchRule().check(mainClasses)
    }
}
