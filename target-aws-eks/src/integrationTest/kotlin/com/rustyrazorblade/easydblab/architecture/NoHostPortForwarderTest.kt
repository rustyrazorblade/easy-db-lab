package com.rustyrazorblade.easydblab.architecture

import com.tngtech.archunit.core.importer.ClassFileImporter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Keeps this module's integration tier, and the LocalStack fixtures on its classpath, off
 * Testcontainers' host port forwarder ([HostPortForwarderRule]), as root's `NoHostPortForwarderTest`
 * keeps root's. Root's test holds the rule's controls; this one reads this module's compiled
 * integration and fixture classes.
 */
class NoHostPortForwarderTest {
    private val root = "com.rustyrazorblade.easydblab"

    @Test
    fun `no integration class starts the sshd port forwarder`() {
        val classes =
            ClassFileImporter()
                .withImportOption(HostPortForwarderRule.integrationTierAndFixtures)
                .importPackages(root)
        assertThat(classes.map { it.name })
            .contains("$root.services.aws.eks.EksTeardownVpcIntegrationTest", "$root.SharedLocalStack")

        HostPortForwarderRule.rule().check(classes)
    }
}
