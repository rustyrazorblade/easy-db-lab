package com.rustyrazorblade.easydblab.architecture

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps root's unit tier off the LocalStack container. Root's `src/test` uses the `:target-aws` test
 * fixtures for their mocked AWS bindings, and those fixtures also hold `SharedLocalStack` and
 * `LocalStackS3`, which start a container. Their API names no Testcontainers type, so a unit test
 * that calls them compiles and runs under `test`, where no Docker is promised. The integration tier
 * is the only tier that may start a container.
 *
 * This rule's own package names the fixtures in its checks, so it is not scanned.
 */
class UnitTierStartsNoLocalStackTest {
    private val fixture = Regex("""\b(SharedLocalStack|LocalStackS3)\b""")

    @Test
    fun `no unit test calls the LocalStack fixtures`() {
        val sources =
            File(UNIT_SOURCES)
                .walkTopDown()
                .onEnter { it.name != ARCHITECTURE_PACKAGE }
                .filter { it.isFile && it.extension == "kt" }
                .toList()
        assertThat(sources).isNotEmpty()

        val uses =
            sources.flatMap { file ->
                KotlinCodeScan
                    .codeLines(file.readLines())
                    .filter { (_, code) -> fixture.containsMatchIn(code) }
                    .map { (index, code) -> "${file.invariantSeparatorsPath}:${index + 1}: $code" }
            }
        assertThat(uses).isEmpty()
    }

    private companion object {
        const val UNIT_SOURCES = "src/test/kotlin"
        const val ARCHITECTURE_PACKAGE = "architecture"
    }
}
