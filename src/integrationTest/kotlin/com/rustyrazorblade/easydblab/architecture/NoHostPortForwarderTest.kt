package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.architecture.fixtures.ExposesHostPorts
import com.rustyrazorblade.easydblab.architecture.fixtures.GivesContainerHostAccess
import com.tngtech.archunit.base.DescribedPredicate.describe
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaMethodCall
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer

/**
 * Keeps root's integration tier, and the `:target-aws` LocalStack fixtures it uses, off Testcontainers'
 * host port forwarder.
 *
 * `Testcontainers.exposeHostPorts` starts one sshd container per JVM and gives each later container
 * the name `host.testcontainers.internal`. If that sshd fails to start once, Testcontainers still
 * records the port as exposed. Every later call then returns at once, and every later container starts
 * without the name, so a backend's S3 lookup fails and the backend exits. One transient Docker error
 * failed 12 tests in three classes that way. A container reaches LocalStack at
 * `SharedLocalStack.networkAddress()` instead.
 *
 * The rule reads compiled classes: a call to `exposeHostPorts`, or to `withAccessToHost` on any
 * container, which starts the same forwarder. `:target-aws`'s own integration tier has the same rule.
 */
class NoHostPortForwarderTest {
    private val root = "com.rustyrazorblade.easydblab"

    // This tier's own classes, and the LocalStack fixtures, as a classes directory or a jar.
    private val integrationTierOnly =
        ImportOption { it.contains("/integrationTest/") || it.contains("localStackFixtures") || it.contains("local-stack-fixtures") }

    // The rule's controls, which break it on purpose.
    private val noControls = ImportOption { !it.contains("/architecture/fixtures/") }

    private val integrationClasses: JavaClasses =
        ClassFileImporter()
            .withImportOption(integrationTierOnly)
            .withImportOption(noControls)
            .importPackages(root)

    @Test
    fun `the scanned set holds this tier and the LocalStack fixtures`() {
        assertThat(integrationClasses.map { it.name })
            .contains("$root.DistributionSmokeTest", "$root.SharedLocalStack")
            .doesNotContain("$root.MainKt", "$root.BaseKoinTest", ExposesHostPorts::class.java.name)
    }

    @Test
    fun `no integration class starts the sshd port forwarder`() {
        forwarderRule().check(integrationClasses)
    }

    @Test
    fun `the forwarder rule fails on a class that exposes host ports or gives a container host access`() {
        val violating = ClassFileImporter().importClasses(ExposesHostPorts::class.java, GivesContainerHostAccess::class.java)

        assertThatThrownBy { forwarderRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("${ExposesHostPorts::class.java.name}.expose()")
            .hasMessageContaining("${GivesContainerHostAccess::class.java.name}.open(")
    }

    private fun forwarderRule() =
        noClasses()
            .should()
            .callMethodWhere(
                describe("start the sshd host port forwarder") { call: JavaMethodCall ->
                    val target = call.target
                    when (target.name) {
                        "exposeHostPorts" -> target.owner.isAssignableTo(Testcontainers::class.java)
                        "withAccessToHost" -> target.owner.isAssignableTo(GenericContainer::class.java)
                        else -> false
                    }
                },
            )
}
