package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.architecture.fixtures.BranchesOnTargetVariant
import com.rustyrazorblade.easydblab.architecture.fixtures.NamesConcretePlugin
import com.rustyrazorblade.easydblab.architecture.fixtures.TestsConcreteDestination
import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.configuration.Infrastructure
import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.aws.AwsInfrastructure
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsTargetPlugin
import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination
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
 * A class outside the target modules must not name a concrete [Location], [Infrastructure] or
 * [TargetPlugin] class, and must not test a value against a concrete [TargetInitConfig] or
 * [Destination] class (`is`, `as?`, a `when` on the class). Core finds a plugin only through
 * [com.rustyrazorblade.easydblab.configuration.TargetPlugins] by its `type`.
 *
 * `Init` still builds the AWS init settings until Phase 5 moves it, so naming that class is
 * allowed; branching on it is not. There is no exception: `LegacyTargetRead`, which rewrites the
 * files written before 4b, names the AWS types only through their `TYPE` constants, which compile
 * to strings, and the init settings' serializer.
 *
 * One known gap remains. `profile setup` and `profile show` in root still read the AWS destination
 * through `Profile.awsOrNull`, a `:target-aws` extension whose `as?` lives in the target module, so
 * this rule does not see it. Task 10 of #1303 (PR B) moves `profile show` to the neutral
 * `ShownSetting` rows and the AWS setup body behind the destination picker.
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
    fun `the branching rule fails on a class that names a concrete plugin`() {
        val violating = ClassFileImporter().importClasses(NamesConcretePlugin::class.java)

        assertThatThrownBy { branchingRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("${NamesConcretePlugin::class.java.name} names ${AwsTargetPlugin::class.java.name}")
    }

    @Test
    fun `the branching rule fails on a class that tests a value against a concrete destination`() {
        val violating = ClassFileImporter().importClasses(TestsConcreteDestination::class.java)

        assertThatThrownBy { branchingRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("${TestsConcreteDestination::class.java.name} tests a value against ${AwsDestination::class.java.name}")
    }

    private fun branchingRule(): ArchRule =
        classes()
            .that(
                describe("are outside the target modules") { javaClass: JavaClass -> !isInTargetModule(javaClass) },
            ).should(notBranchOnATargetVariant)

    private val notBranchOnATargetVariant =
        object : ArchCondition<JavaClass>(
            "not name a concrete location, infrastructure or plugin, nor test against concrete init settings or a concrete destination",
        ) {
            override fun check(
                item: JavaClass,
                events: ConditionEvents,
            ) {
                item.directDependenciesFromSelf
                    .map { it.targetClass.baseComponentType }
                    .filter { named -> NAMED_MODELS.any { isVariantOf(named, it) } }
                    .map { it.name }
                    .distinct()
                    .forEach { events.add(SimpleConditionEvent.violated(item, "${item.name} names $it")) }
                item.codeUnits
                    .flatMap { it.instanceofChecks }
                    .map { it.rawType }
                    .filter { tested -> TESTED_MODELS.any { isVariantOf(tested, it) } }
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

        /** The open model types whose concrete classes core must not name. */
        val NAMED_MODELS = listOf(Location::class.java, Infrastructure::class.java, TargetPlugin::class.java)

        /** The open model types whose concrete classes core must not test a value against. */
        val TESTED_MODELS = listOf(TargetInitConfig::class.java, Destination::class.java)
    }
}
