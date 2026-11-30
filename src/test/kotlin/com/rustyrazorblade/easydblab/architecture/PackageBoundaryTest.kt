package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.architecture.fixtures.AwsRetryOutsideAdapter
import com.rustyrazorblade.easydblab.architecture.fixtures.SdkOnlyInCatch
import com.rustyrazorblade.easydblab.architecture.fixtures.SdkTypeInField
import com.rustyrazorblade.easydblab.kernel.fixtures.KernelUsesUpperLayers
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
 * Where cloud SDK types may appear, and which package dependencies stay broken.
 *
 * The AWS SDK belongs to the AWS adapter packages (`providers.aws..` and `services.aws..` in the CLI,
 * `compactorlease.aws..` in the lease agent module); anything else that names an SDK type blocks a
 * second cloud. These rules scan main classes only, carry no allowlist, and read compiled bytecode, so
 * they also see types no import shows (an inferred return type, a reified binding, a class literal).
 * The lease agent module shares the package root and is on the classpath, so the same scan covers it.
 */
class PackageBoundaryTest {
    private val root = "com.rustyrazorblade.easydblab"
    private val sdk = "software.amazon.awssdk.."
    private val adapters = arrayOf("$root.providers.aws..", "$root.services.aws..", "$root.compactorlease.aws..")

    private val mainClasses: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .importPackages(root)

    @Test
    fun `the scanned set holds both entry points and no test support`() {
        val names = mainClasses.map { it.name }

        assertThat(names).contains("$root.MainKt", "$root.compactorlease.LeaseAgentMainKt")
        assertThat(names).doesNotContain("$root.BaseKoinTest")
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
     * Code that is not AWS retries and polls through `kernel.retry`, so a second provider's adapter and
     * the neutral layers never import `providers.aws` to wait. The AWS policies (`RetryUtil`) and the
     * AWS wait (`pollUntilOrTimeout`, `isTransientAwsFailure`, in `PollUntilKt`) are adapter-only.
     * `Up` still calls the `withVpcAutoCidrRetry` wrapper until the auto-CIDR loop moves into the
     * adapter (#1244), so the wrappers file is not named here.
     */
    @Test
    fun `no class outside the adapters uses the AWS retry policies or the AWS wait`() {
        awsRetryRule().check(mainClasses)
    }

    @Test
    fun `the AWS retry rule fails on a class outside the adapters that uses them`() {
        val violating = ClassFileImporter().importClasses(AwsRetryOutsideAdapter::class.java)

        assertThatThrownBy { awsRetryRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("$root.providers.aws.RetryUtil")
            .hasMessageContaining("$root.providers.aws.PollUntilKt")
    }

    private fun awsRetryRule() =
        noClasses()
            .that()
            .resideOutsideOfPackages(*adapters)
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName("$root.providers.aws.RetryUtil")
            .orShould()
            .dependOnClassesThat()
            .haveFullyQualifiedName("$root.providers.aws.PollUntilKt")

    /** The kernel is the bottom layer: commands, services and providers all use it, so it uses none of them. */
    @Test
    fun `the kernel does not depend on commands, services, providers, exceptions or proxy`() {
        kernelLayerRule().check(mainClasses)
    }

    @Test
    fun `the kernel rule fails on a kernel class that uses a service, an exception and the proxy`() {
        val violating = ClassFileImporter().importClasses(KernelUsesUpperLayers::class.java)

        assertThatThrownBy { kernelLayerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(KernelUsesUpperLayers::class.java.name)
            .hasMessageContaining("$root.services.K8sService")
            .hasMessageContaining("$root.exceptions.ConfigurationException")
            .hasMessageContaining("$root.proxy.ProxyConstants")
    }

    private fun kernelLayerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.kernel..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "$root.commands..",
                "$root.services..",
                "$root.providers..",
                "$root.exceptions..",
                "$root.proxy..",
            )

    @Test
    fun `providers do not depend on services`() {
        noClasses()
            .that()
            .resideInAPackage("$root.providers..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.services..")
            .check(mainClasses)
    }

    @Test
    fun `configuration does not depend on providers`() {
        noClasses()
            .that()
            .resideInAPackage("$root.configuration..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.providers..")
            .check(mainClasses)
    }

    /**
     * The profile model and its store name no destination type, so a second destination adds its own
     * package beside `aws` without changing them.
     *
     * Control: import `AwsDestination` in `ProfileStore`; the rule fails naming it.
     */
    @Test
    fun `the profile core does not depend on the AWS destination`() {
        noClasses()
            .that()
            .resideInAPackage("$root.configuration.profile")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.configuration.profile.aws..")
            .check(mainClasses)
    }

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
