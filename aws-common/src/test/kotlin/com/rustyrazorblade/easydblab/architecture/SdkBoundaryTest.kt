package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.architecture.SdkBoundaryRules.ROOT_PACKAGE
import com.rustyrazorblade.easydblab.architecture.fixtures.SdkOnlyInCatch
import com.rustyrazorblade.easydblab.architecture.fixtures.SdkTypeInField
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * Where the AWS SDK may appear in `:aws-common`'s own main classes ([SdkBoundaryRules]), with the
 * controls that prove each rule fails on a violating class. The controls name SDK types, so they
 * live in a module whose classpath holds the SDK. `:target-aws` runs the same rules over its own
 * classpath.
 */
class SdkBoundaryTest {
    private val mainClasses: JavaClasses = SdkBoundaryRules.mainClasses()

    @Test
    fun `the scanned set holds this module's classes and no test support`() {
        val names = mainClasses.map { it.name }

        assertThat(names).contains(
            "$ROOT_PACKAGE.providers.aws.AwsErrorHandler",
            "$ROOT_PACKAGE.services.aws.S3ObjectStore",
            "$ROOT_PACKAGE.common.AwsConstants",
        )
        assertThat(names).doesNotContain(
            SdkBoundaryRules::class.java.name,
            SdkTypeInField::class.java.name,
            SdkBoundaryTest::class.java.name,
        )
    }

    @Test
    fun `no class outside the adapters depends on an SDK type`() {
        SdkBoundaryRules.sdkDependencyRule().check(mainClasses)
    }

    @Test
    fun `no code outside the adapters catches an SDK throwable`() {
        SdkBoundaryRules.sdkCatchRule().check(mainClasses)
    }

    @Test
    fun `the dependency rule fails on a class outside the adapters that holds an SDK type`() {
        val violating = ClassFileImporter().importClasses(SdkTypeInField::class.java)

        assertThatThrownBy { SdkBoundaryRules.sdkDependencyRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("SdkTypeInField")
    }

    @Test
    fun `the catch rule fails on a class outside the adapters that names an SDK type only in a catch`() {
        val violating = ClassFileImporter().importClasses(SdkOnlyInCatch::class.java)

        assertThatThrownBy { SdkBoundaryRules.sdkCatchRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("SdkOnlyInCatch")
            .hasMessageContaining("software.amazon.awssdk.core.exception.SdkException")
    }
}
