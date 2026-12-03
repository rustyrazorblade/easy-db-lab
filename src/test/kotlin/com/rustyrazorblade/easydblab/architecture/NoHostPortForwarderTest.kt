package com.rustyrazorblade.easydblab.architecture

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps the integration tier off Testcontainers' host port forwarder.
 *
 * `Testcontainers.exposeHostPorts` starts one sshd container per JVM and gives each later container
 * the name `host.testcontainers.internal`. If that sshd fails to start once, Testcontainers still
 * records the port as exposed. Every later call then returns at once, and every later container starts
 * without the name, so a backend's S3 lookup fails and the backend exits. One transient Docker error
 * failed 12 tests in three classes that way. A container reaches LocalStack at
 * `SharedLocalStack.networkAddress()` instead.
 */
class NoHostPortForwarderTest {
    private val forwarder = Regex("""exposeHostPorts|withAccessToHost|host\.testcontainers\.internal""")

    @Test
    fun `no integration test reaches the host through the sshd port forwarder`() {
        val sources = File(INTEGRATION_SOURCES).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertThat(sources).isNotEmpty()

        val uses =
            sources.flatMap { file ->
                file
                    .readLines()
                    .withIndex()
                    .filter { (_, line) -> forwarder.containsMatchIn(line) && !line.trimStart().startsWith("*") }
                    .map { (index, line) -> "${file.invariantSeparatorsPath}:${index + 1}: ${line.trim()}" }
            }
        assertThat(uses).isEmpty()
    }

    private companion object {
        const val INTEGRATION_SOURCES = "src/integrationTest/kotlin"
    }
}
