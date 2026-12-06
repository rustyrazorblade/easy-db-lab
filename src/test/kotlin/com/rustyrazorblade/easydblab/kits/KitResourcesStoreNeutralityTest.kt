package com.rustyrazorblade.easydblab.kits

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * No packaged kit names a cloud's object store. A kit reaches its store through the `STORE_*`
 * variables (`KitStoreVariables`), and checks one through a typed step the CLI runs, so the same
 * kit works whichever provider fills the variables. There is no exemption: a kit that needs a new
 * kind of store access gets it through the contract.
 */
class KitResourcesStoreNeutralityTest {
    /**
     * Every file of every kit directory (one holding a `kit.yaml`) on the classpath. The kits
     * package's other roots, the compiled test classes and the package's `CLAUDE.md`, are not kits.
     */
    private fun kitFiles(): List<File> =
        javaClass.classLoader
            .getResources(KITS_RESOURCE_DIR)
            .toList()
            .flatMap { url -> File(url.toURI()).listFiles().orEmpty().toList() }
            .filter { File(it, KIT_YAML).isFile }
            .flatMap { kit -> kit.walkTopDown().filter { it.isFile }.toList() }

    @Test
    fun `no packaged kit file calls the AWS S3 CLI or names an s3 URI`() {
        val files = kitFiles()
        val offenders =
            files.flatMap { file ->
                file
                    .readLines()
                    .mapIndexedNotNull { index, line ->
                        FORBIDDEN.firstOrNull { it.containsMatchIn(line) }?.let {
                            "${file.path.substringAfter(KITS_RESOURCE_DIR)}:${index + 1}: ${line.trim()}"
                        }
                    }
            }

        assertThat(files.map { it.name }).contains(KIT_YAML)
        assertThat(files).anyMatch { it.path.endsWith("clickhouse/$KIT_YAML") }
        assertThat(offenders).isEmpty()
    }

    private companion object {
        const val KITS_RESOURCE_DIR = "com/rustyrazorblade/easydblab/kits"
        const val KIT_YAML = "kit.yaml"
        val FORBIDDEN = listOf(Regex("""aws\s+s3"""), Regex("""s3://""", RegexOption.IGNORE_CASE))
    }
}
