package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.architecture.fixtures.SdkOnlyInCatch
import com.rustyrazorblade.easydblab.architecture.fixtures.SdkTypeInField
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaCodeUnit
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchCondition
import com.tngtech.archunit.lang.ConditionEvents
import com.tngtech.archunit.lang.SimpleConditionEvent
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * Where the AWS SDK may appear in the modules that have it on their classpath.
 *
 * The SDK belongs to the AWS adapter packages (`providers.aws..` and `services.aws..`, and
 * `compactorlease.aws..` in the lease agent module); anything else that names an SDK type blocks a
 * second cloud. This module and the lease agent module are the only ones whose classpath holds the
 * SDK, so the rules live here, beside their controls, which name SDK types. The root module and
 * `:target-api` hold no SDK, so the compiler refuses an SDK type in their code.
 *
 * The rules scan main classes only, carry no allowlist, and read compiled bytecode, so they also see
 * types no import shows (an inferred return type, a reified binding, a class literal).
 */
class SdkBoundaryTest {
    private val root = "com.rustyrazorblade.easydblab"
    private val sdk = "software.amazon.awssdk.."
    private val adapters = arrayOf("$root.providers.aws..", "$root.services.aws..", "$root.compactorlease.aws..")

    // DoNotIncludeTests knows only the test output directories. The test fixtures reach this
    // classpath as `*-test-fixtures.jar` (or a `testFixtures` classes directory) and are test code
    // too, so they are left out the same way.
    private val noTestFixtures = ImportOption { !it.contains("-test-fixtures") && !it.contains("/testFixtures/") }

    private val mainClasses: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .withImportOption(noTestFixtures)
            .importPackages(root)

    @Test
    fun `the scanned set holds both SDK modules and no test support`() {
        val names = mainClasses.map { it.name }

        assertThat(names).contains(
            "$root.providers.aws.AwsClientsModuleKt",
            "$root.compactorlease.aws.S3ConditionalObjects",
            "$root.services.bringup.aws.Ec2InstanceFleet",
        )
        assertThat(names).doesNotContain("$root.AwsSdkStubs", "$root.SharedLocalStack", SdkTypeInField::class.java.name)
    }

    @Test
    fun `no class outside the adapters depends on an SDK type`() {
        sdkDependencyRule().check(mainClasses)
    }

    @Test
    fun `no code outside the adapters catches an SDK throwable`() {
        sdkCatchRule().check(mainClasses)
    }

    @Test
    fun `the dependency rule fails on a class outside the adapters that holds an SDK type`() {
        val violating = ClassFileImporter().importClasses(SdkTypeInField::class.java)

        assertThatThrownBy { sdkDependencyRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("SdkTypeInField")
    }

    @Test
    fun `the catch rule fails on a class outside the adapters that names an SDK type only in a catch`() {
        val violating = ClassFileImporter().importClasses(SdkOnlyInCatch::class.java)

        assertThatThrownBy { sdkCatchRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("SdkOnlyInCatch")
            .hasMessageContaining("software.amazon.awssdk.core.exception.SdkException")
    }

    private fun sdkDependencyRule() =
        noClasses()
            .that()
            .resideOutsideOfPackages(*adapters)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(sdk)

    private fun sdkCatchRule() =
        codeUnits()
            .that()
            .areDeclaredInClassesThat()
            .resideOutsideOfPackages(*adapters)
            .should(notCatchSdkThrowables())

    /**
     * ArchUnit's dependency rule misses an SDK type that appears only in a `catch` clause, so this
     * reads each code unit's try-catch blocks. The message names the method, the SDK type and where.
     */
    private fun notCatchSdkThrowables(): ArchCondition<JavaCodeUnit> =
        object : ArchCondition<JavaCodeUnit>("not catch a software.amazon.awssdk throwable") {
            override fun check(
                unit: JavaCodeUnit,
                events: ConditionEvents,
            ) {
                unit.tryCatchBlocks
                    .flatMap { it.caughtThrowables }
                    .filter { isSdk(it) }
                    .forEach { caught ->
                        events.add(
                            SimpleConditionEvent.violated(
                                unit,
                                "${unit.fullName} catches ${caught.name} (${unit.sourceCodeLocation})",
                            ),
                        )
                    }
            }

            private fun isSdk(type: JavaClass): Boolean = type.packageName.startsWith("software.amazon.awssdk")
        }
}
