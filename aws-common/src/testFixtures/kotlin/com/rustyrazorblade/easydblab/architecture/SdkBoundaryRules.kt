package com.rustyrazorblade.easydblab.architecture

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaCodeUnit
import com.tngtech.archunit.core.domain.PackageMatcher
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchCondition
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.ConditionEvents
import com.tngtech.archunit.lang.SimpleConditionEvent
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses

/**
 * The rules for where the AWS SDK may appear, shared by every module whose classpath holds it.
 *
 * The SDK belongs to the AWS adapter packages (`providers.aws..` and `services.aws..`, and
 * `compactorlease.aws..` in the lease agent module); anything else that names an SDK type blocks a
 * second cloud. Each SDK module runs these rules over the main classes on its own test classpath,
 * with no allowlist. `:aws-common`'s `SdkBoundaryTest` also holds the controls that prove each rule
 * fails on a violating class.
 *
 * The rules read compiled bytecode, so they also see types no import shows (an inferred return
 * type, a reified binding, a class literal).
 */
object SdkBoundaryRules {
    const val ROOT_PACKAGE = "com.rustyrazorblade.easydblab"

    private const val SDK = "software.amazon.awssdk.."
    private val adapters =
        listOf("$ROOT_PACKAGE.providers.aws..", "$ROOT_PACKAGE.services.aws..", "$ROOT_PACKAGE.compactorlease.aws..")
            .map(PackageMatcher::of)

    private val outsideAdapters: DescribedPredicate<JavaClass> =
        DescribedPredicate.describe("reside outside the AWS adapter packages") { javaClass: JavaClass ->
            adapters.none { it.matches(javaClass.packageName) }
        }

    // DoNotIncludeTests knows only the test output directories. The test fixtures reach a test
    // classpath as `*-test-fixtures.jar` (or a `testFixtures` classes directory) and are test code
    // too, so they are left out the same way.
    private val noTestFixtures = ImportOption { !it.contains("-test-fixtures") && !it.contains("/testFixtures/") }

    /** Every main class of the project on the calling module's test classpath, without test code or test fixtures. */
    fun mainClasses(): JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .withImportOption(noTestFixtures)
            .importPackages(ROOT_PACKAGE)

    /** No class outside the adapter packages depends on an SDK type. */
    fun sdkDependencyRule(): ArchRule =
        noClasses()
            .that(outsideAdapters)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(SDK)

    /** No code outside the adapter packages catches an SDK throwable. */
    fun sdkCatchRule(): ArchRule =
        codeUnits()
            .that()
            .areDeclaredInClassesThat(outsideAdapters)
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
