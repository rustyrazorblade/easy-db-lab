package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.architecture.SdkBoundaryRules.ROOT_PACKAGE
import com.tngtech.archunit.core.domain.JavaClasses
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Where the AWS SDK may appear in the main classes on this module's test classpath: this module's,
 * `:aws-common`'s and `:target-api`'s. The rules are [SdkBoundaryRules], whose controls are in
 * `:aws-common`.
 */
class SdkBoundaryTest {
    private val mainClasses: JavaClasses = SdkBoundaryRules.mainClasses()

    @Test
    fun `the scanned set holds this module and its AWS library, and no test support`() {
        val names = mainClasses.map { it.name }

        assertThat(names).contains(
            "$ROOT_PACKAGE.services.aws.eks.AwsEksTargetPlugin",
            "$ROOT_PACKAGE.services.aws.eks.AwsEksProfileSetupFlow",
            "$ROOT_PACKAGE.providers.aws.S3BucketAdminClient",
        )
        assertThat(names).doesNotContain(SdkBoundaryTest::class.java.name)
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
