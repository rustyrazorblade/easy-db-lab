package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** How kit.yaml decodes its workload hooks and capabilities, and what stepsForPhase returns for a phase with no steps. */
class KitHooksAndCapabilitiesConfigTest {
    private fun parse(yaml: String): KitConfig = installConfigYaml.decodeFromString(KitConfig.serializer(), yaml)

    @Test
    fun `hooks absent when not declared`() {
        val config = parse("name: mydb")
        assertThat(config.hooks).isNull()
    }

    @Test
    fun `parses post-workload-start hook with script`() {
        val config =
            parse(
                """
                name: presto
                hooks:
                  post-workload-start:
                    script: bin/update-catalogs.sh
                """.trimIndent(),
            )
        val hook = requireNotNull(config.hooks?.postWorkloadStart)
        assertThat(hook.script).isEqualTo("bin/update-catalogs.sh")
        assertThat(hook.workloads).isEmpty()
    }

    @Test
    fun `parses post-workload-stop hook with script`() {
        val config =
            parse(
                """
                name: presto
                hooks:
                  post-workload-stop:
                    script: bin/update-catalogs.sh
                """.trimIndent(),
            )
        val hook = requireNotNull(config.hooks?.postWorkloadStop)
        assertThat(hook.script).isEqualTo("bin/update-catalogs.sh")
        assertThat(hook.workloads).isEmpty()
    }

    @Test
    fun `parses both hooks in a single config`() {
        val config =
            parse(
                """
                name: presto
                hooks:
                  post-workload-start:
                    script: bin/update-catalogs.sh
                  post-workload-stop:
                    script: bin/update-catalogs.sh
                """.trimIndent(),
            )
        assertThat(config.hooks?.postWorkloadStart).isNotNull()
        assertThat(config.hooks?.postWorkloadStop).isNotNull()
    }

    @Test
    fun `parses hook with workload scoping list`() {
        val config =
            parse(
                """
                name: presto
                hooks:
                  post-workload-start:
                    script: bin/update-catalogs.sh
                    workloads:
                      - cassandra
                      - clickhouse
                """.trimIndent(),
            )
        val hook = requireNotNull(config.hooks?.postWorkloadStart)
        assertThat(hook.workloads).containsExactly("cassandra", "clickhouse")
    }

    @Test
    fun `stepsForPhase returns empty list for unknown phase name`() {
        val config = parse("name: mydb")
        // Previously threw; now returns empty so script-only phases (e.g. update-catalogs)
        // can fall through to the kit's bin/ script (KitDirectory.script).
        assertThat(config.stepsForPhase("update-catalogs")).isEmpty()
    }

    @Test
    fun `stepsForPhase returns empty list for known phase with no steps`() {
        val config = parse("name: mydb")
        assertThat(config.stepsForPhase("start")).isEmpty()
    }

    @Test
    fun `capabilities defaults to empty list when not declared`() {
        val config = parse("name: mydb")
        assertThat(config.capabilities).isEmpty()
    }

    @Test
    fun `parses sql capability with all fields`() {
        val config =
            parse(
                """
                name: mydb
                capabilities:
                  - type: sql
                    user: easy-db-lab
                    driver-class: com.facebook.presto.jdbc.PrestoDriver
                """.trimIndent(),
            )
        assertThat(config.capabilities).hasSize(1)
        val cap = config.capabilities[0]
        assertThat(cap.type).isEqualTo("sql")
        assertThat(cap.user).isEqualTo("easy-db-lab")
        assertThat(cap.driverClass).isEqualTo("com.facebook.presto.jdbc.PrestoDriver")
    }

    @Test
    fun `parses sql capability with defaults`() {
        val config =
            parse(
                """
                name: mydb
                capabilities:
                  - type: sql
                """.trimIndent(),
            )
        val cap = config.capabilities[0]
        assertThat(cap.user).isEmpty()
        assertThat(cap.driverClass).isEmpty()
    }

    @Test
    fun `unknown capability type parses without error`() {
        val config =
            parse(
                """
                name: mydb
                capabilities:
                  - type: tpch-load
                    user: test
                """.trimIndent(),
            )
        assertThat(config.capabilities).hasSize(1)
        assertThat(config.capabilities[0].type).isEqualTo("tpch-load")
    }
}
