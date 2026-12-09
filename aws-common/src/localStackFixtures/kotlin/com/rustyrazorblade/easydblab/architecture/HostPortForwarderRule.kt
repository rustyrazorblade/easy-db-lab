package com.rustyrazorblade.easydblab.architecture

import com.tngtech.archunit.base.DescribedPredicate.describe
import com.tngtech.archunit.core.domain.JavaMethodCall
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.testcontainers.Testcontainers
import org.testcontainers.containers.GenericContainer

/**
 * The rule that keeps an integration tier off Testcontainers' host port forwarder, shared by every
 * module whose integration tier uses `SharedLocalStack`.
 *
 * `Testcontainers.exposeHostPorts`, and `withAccessToHost` on any container, start one sshd container
 * per JVM. If that sshd fails to start once, every later container in the JVM starts without the
 * `host.testcontainers.internal` name, so a container reaches LocalStack at
 * `SharedLocalStack.networkAddress()` instead. Each module's `NoHostPortForwarderTest` runs this rule
 * over its own integration classes; root's test also holds the controls that prove it fails.
 */
object HostPortForwarderRule {
    /**
     * The classes the rule reads: the calling module's integration tier and every LocalStack fixture
     * feature on its classpath, whether it arrives as a classes directory (`localStackFixtures`) or a
     * jar (`*-local-stack-fixtures.jar`).
     */
    val integrationTierAndFixtures: ImportOption =
        ImportOption { it.contains("/integrationTest/") || it.contains("localStackFixtures") || it.contains("local-stack-fixtures") }

    /** No class calls `Testcontainers.exposeHostPorts` or a container's `withAccessToHost`. */
    fun rule(): ArchRule =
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
