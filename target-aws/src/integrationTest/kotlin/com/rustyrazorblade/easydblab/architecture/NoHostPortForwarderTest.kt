package com.rustyrazorblade.easydblab.architecture

import com.tngtech.archunit.core.importer.ClassFileImporter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Keeps this module's integration tier, and its LocalStack fixtures, off Testcontainers' host port
 * forwarder ([HostPortForwarderRule]), as root's `NoHostPortForwarderTest` keeps root's. Root's test
 * holds the rule's controls; this one reads this module's compiled integration and fixture classes.
 */
class NoHostPortForwarderTest {
    private val root = "com.rustyrazorblade.easydblab"

    @Test
    fun `no integration class starts the sshd port forwarder`() {
        val classes =
            ClassFileImporter()
                .withImportOption { it.contains("/integrationTest/") || it.contains("/localStackFixtures/") }
                .importPackages(root)
        assertThat(classes.map { it.name })
            .contains("$root.services.aws.S3CompactorLeaseSourceIntegrationTest", "$root.LocalStackAws")

        HostPortForwarderRule.rule().check(classes)
    }
}
