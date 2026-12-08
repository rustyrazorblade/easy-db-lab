package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.architecture.fixtures.BranchesOnTargetVariant
import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.configuration.Infrastructure
import com.rustyrazorblade.easydblab.configuration.LegacyTargetRead
import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInfrastructure
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation
import com.tngtech.archunit.base.DescribedPredicate.describe
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaModifier
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchCondition
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.ConditionEvents
import com.tngtech.archunit.lang.SimpleConditionEvent
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * Core never branches on a target variant (#1270, #1062).
 *
 * A class outside the target modules must not name a concrete [Location] or [Infrastructure] class,
 * and must not test a value against a concrete [TargetInitConfig] class (`is`, `as?`, a `when` on the
 * class). `Init` still builds the AWS init settings until Phase 5 moves it, so naming that class is
 * allowed; branching on it is not. [LegacyTargetRead] is the one exception: it reads the files written
 * before 4b, which are all AWS ones.
 *
 * The rule reads compiled main classes, as `PackageBoundaryTest` does, never source text. A class is
 * in a target module when it was loaded from that module's build output.
 */
class TargetBranchingTest {
    private val root = "com.rustyrazorblade.easydblab"

    private val noTestFixtures = ImportOption { !it.contains("-test-fixtures") && !it.contains("/testFixtures/") }

    private val mainClasses: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .withImportOption(noTestFixtures)
            .importPackages(root)

    @Test
    fun `the AWS target's classes are classed as a target module and root's are not`() {
        assertThat(isInTargetModule(mainClasses.get(AwsInfrastructure::class.java))).isTrue()
        assertThat(isInTargetModule(mainClasses.get(AwsLocation::class.java))).isTrue()
        assertThat(isInTargetModule(mainClasses.get(Init::class.java))).isFalse()
        assertThat(isInTargetModule(mainClasses.get(LegacyTargetRead::class.java))).isFalse()
    }

    @Test
    fun `no class outside the target modules branches on a target variant`() {
        branchingRule().check(mainClasses)
    }

    @Test
    fun `the branching rule fails on a when over the location and an is on the init settings`() {
        val violating = ClassFileImporter().importClasses(BranchesOnTargetVariant::class.java)

        assertThatThrownBy { branchingRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("${BranchesOnTargetVariant::class.java.name} names ${AwsLocation::class.java.name}")
            .hasMessageContaining("${BranchesOnTargetVariant::class.java.name} tests a value against ${AwsInitConfig::class.java.name}")
    }

    @Test
    fun `the legacy read names a variant, so its exemption is needed`() {
        val legacyRead = ClassFileImporter().importClasses(LegacyTargetRead::class.java)

        assertThatThrownBy { classes().should(notBranchOnATargetVariant).check(legacyRead) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("${LegacyTargetRead::class.java.name} names ${AwsLocation::class.java.name}")
    }

    private fun branchingRule(): ArchRule =
        classes()
            .that(
                describe("are outside the target modules and are not the legacy read") { javaClass: JavaClass ->
                    !isInTargetModule(javaClass) && !javaClass.isEquivalentTo(LegacyTargetRead::class.java)
                },
            ).should(notBranchOnATargetVariant)

    private val notBranchOnATargetVariant =
        object : ArchCondition<JavaClass>("not name a concrete location or infrastructure, nor test against concrete init settings") {
            override fun check(
                item: JavaClass,
                events: ConditionEvents,
            ) {
                item.directDependenciesFromSelf
                    .map { it.targetClass.baseComponentType }
                    .filter { isVariantOf(it, Location::class.java) || isVariantOf(it, Infrastructure::class.java) }
                    .map { it.name }
                    .distinct()
                    .forEach { events.add(SimpleConditionEvent.violated(item, "${item.name} names $it")) }
                item.codeUnits
                    .flatMap { it.instanceofChecks }
                    .map { it.rawType }
                    .filter { isVariantOf(it, TargetInitConfig::class.java) }
                    .map { it.name }
                    .distinct()
                    .forEach { events.add(SimpleConditionEvent.violated(item, "${item.name} tests a value against $it")) }
            }
        }

    /** Whether [javaClass] is a concrete class of the open model type [model]. */
    private fun isVariantOf(
        javaClass: JavaClass,
        model: Class<*>,
    ): Boolean = !javaClass.isInterface && JavaModifier.ABSTRACT !in javaClass.modifiers && javaClass.isAssignableTo(model)

    private fun isInTargetModule(javaClass: JavaClass): Boolean =
        javaClass.source
            .map { source -> TARGET_MODULES.any { "/$it/" in source.uri.toString() } }
            .orElse(false)

    private companion object {
        /** The target modules, by the directory each one builds in. */
        val TARGET_MODULES = listOf("target-aws")
    }
}
