package com.rustyrazorblade.easydblab.architecture

import com.tngtech.archunit.base.DescribedPredicate.describe
import com.tngtech.archunit.core.domain.JavaMethodCall
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer

/**
 * Keeps this module's integration tier off Testcontainers' host port forwarder, as root's
 * `NoHostPortForwarderTest` keeps root's: a container reaches LocalStack at
 * `SharedLocalStack.networkAddress()`, never through `exposeHostPorts` or `withAccessToHost`, whose
 * sshd container breaks every later container in the JVM when it fails to start once. Root's test
 * holds the rule's controls; this one reads this tier's compiled classes.
 */
class NoHostPortForwarderTest {
    private val root = "com.rustyrazorblade.easydblab"

    @Test
    fun `no integration class starts the sshd port forwarder`() {
        val classes =
            ClassFileImporter()
                .withImportOption { it.contains("/integrationTest/") }
                .importPackages(root)
        assertThat(classes.map { it.name }).contains("$root.services.aws.S3CompactorLeaseSourceIntegrationTest")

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
            ).check(classes)
    }
}
