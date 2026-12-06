package com.rustyrazorblade.easydblab.kits

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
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
    fun `no packaged kit file names the AWS object store or its bucket variables`() {
        val files = kitFiles()
        val offenders =
            files.flatMap { file ->
                file
                    .readLines()
                    .mapIndexedNotNull { index, line ->
                        if (namesAwsStore(line)) "${file.path.substringAfter(KITS_RESOURCE_DIR)}:${index + 1}: ${line.trim()}" else null
                    }
            }

        assertThat(files.map { it.name }).contains(KIT_YAML)
        assertThat(files).anyMatch { it.path.endsWith("clickhouse/$KIT_YAML") }
        assertThat(offenders).isEmpty()
    }

    /**
     * The matcher catches every form a kit has used to name AWS storage, in a script (`${VAR}`) and
     * in a template (`__VAR__`), including the clickhouse disk endpoints this contract replaced, and
     * passes the contract's own variables and a literal public URL.
     */
    @ParameterizedTest
    @MethodSource("lines")
    fun `the matcher tells AWS storage from the contract`(
        line: String,
        forbidden: Boolean,
    ) {
        assertThat(namesAwsStore(line)).isEqualTo(forbidden)
    }

    private fun namesAwsStore(line: String): Boolean = FORBIDDEN.any { it.containsMatchIn(line) }

    companion object {
        @JvmStatic
        fun lines(): List<Arguments> =
            listOf(
                "<endpoint>https://__BUCKET_NAME__.s3.__REGION__.amazonaws.com/clickhouse/</endpoint>" to true,
                "<endpoint>https://__ACCOUNT_BUCKET__.s3.__REGION__.amazonaws.com/clickhouse-backups/</endpoint>" to true,
                "\"--from-literal=FERROSA_S3_ENDPOINT=https://s3.\${REGION}.amazonaws.com\"" to true,
                "\"--from-literal=FERROSA_S3_BUCKET=\${BUCKET_NAME}\"" to true,
                "aws s3 ls \"\${STORE_BACKUP_URL}\"" to true,
                "aws  s3 cp x y" to true,
                "S3://bucket/key" to true,
                "bucket=\$ACCOUNT_BUCKET" to true,
                "<endpoint>__STORE_URL__</endpoint>" to false,
                "\"--from-literal=FERROSA_S3_ENDPOINT=\${STORE_ENDPOINT}\"" to false,
                "\"--from-literal=FERROSA_S3_BUCKET=\${STORE_BUCKET}\"" to false,
                "https://clickhouse-public-datasets.s3.amazonaws.com/hits_compatible/hits.parquet" to false,
            ).map { (line, forbidden) -> Arguments.of(line, forbidden) }

        private const val KITS_RESOURCE_DIR = "com/rustyrazorblade/easydblab/kits"
        private const val KIT_YAML = "kit.yaml"

        /** A kit variable as a script (`${VAR}`, `$VAR`) or a template (`__VAR__`) writes it. */
        private const val VARIABLE = """(?:\$\{\w+}|\$\w+|__\w+__)"""

        /**
         * The AWS S3 CLI, an `s3://` URI, an AWS host built from a kit variable (such as
         * `s3.${REGION}.amazonaws.com` or `__BUCKET_NAME__.s3.__REGION__.amazonaws.com`), and the
         * AWS-only bucket variables in any form. A literal public URL, such as a public dataset's,
         * is not the kit's store and is allowed.
         */
        private val FORBIDDEN =
            listOf(
                Regex("""aws\s+s3"""),
                Regex("""s3://""", RegexOption.IGNORE_CASE),
                Regex("""$VARIABLE\S*amazonaws\.com|amazonaws\.com\S*$VARIABLE"""),
                Regex("""(?:\$\{|\$|__)(?:BUCKET_NAME|ACCOUNT_BUCKET)(?:}|__|\b)"""),
            )
    }
}
