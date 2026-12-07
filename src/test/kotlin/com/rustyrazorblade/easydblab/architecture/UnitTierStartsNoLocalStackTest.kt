package com.rustyrazorblade.easydblab.architecture

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps the unit tiers off the LocalStack container. Root's `src/test` uses the `:target-aws` test
 * fixtures for their mocked AWS bindings, and target-aws's own `src/test` sees them too. Those
 * fixtures also hold `SharedLocalStack` and `LocalStackS3`, which start a container. Their API names
 * no Testcontainers type, so a unit test that calls them compiles and runs under `test`, where no
 * Docker is promised. The integration tier is the only tier that may start a container.
 *
 * Root's `architecture` package names the fixtures in its checks, so it alone is not scanned.
 */
class UnitTierStartsNoLocalStackTest {
    private val fixture = Regex("""\b(SharedLocalStack|LocalStackS3)\b""")

    @Test
    fun `no unit test calls the LocalStack fixtures`() {
        val ownPackage = File(ROOT_UNIT_SOURCES, ARCHITECTURE_PACKAGE)
        val sources =
            UNIT_SOURCE_TREES.flatMap { tree ->
                File(tree)
                    .walkTopDown()
                    .onEnter { it != ownPackage }
                    .filter { it.isFile && it.extension == "kt" }
                    .toList()
                    .also { assertThat(it).describedAs("Kotlin sources under %s", tree).isNotEmpty() }
            }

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
        const val ROOT_UNIT_SOURCES = "src/test/kotlin"
        const val ARCHITECTURE_PACKAGE = "com/rustyrazorblade/easydblab/architecture"

        /** Root's unit tier, and target-aws's, which reaches its own fixtures. */
        val UNIT_SOURCE_TREES = listOf(ROOT_UNIT_SOURCES, "target-aws/src/test/kotlin")
    }
}
