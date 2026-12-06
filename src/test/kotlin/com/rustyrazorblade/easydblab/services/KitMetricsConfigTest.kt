package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** How kit.yaml decodes its metrics block, its backup and restore phases, and its dashboards. */
class KitMetricsConfigTest {
    private fun parse(yaml: String): KitConfig = installConfigYaml.decodeFromString(KitConfig.serializer(), yaml)

    @Test
    fun `parses single scrape target as list with explicit path`() {
        val config =
            parse(
                """
                name: clickhouse
                metrics:
                  - type: scrape
                    port: 9363
                    path: /metrics
                """.trimIndent(),
            )
        assertThat(config.metrics).hasSize(1)
        val metrics = config.metrics[0] as KitMetrics.Scrape
        assertThat(metrics.port).isEqualTo(9363)
        assertThat(metrics.path).isEqualTo("/metrics")
    }

    @Test
    fun `parses scrape metrics with default path`() {
        val config =
            parse(
                """
                name: mydb
                metrics:
                  - type: scrape
                    port: 9100
                """.trimIndent(),
            )
        assertThat(config.metrics).hasSize(1)
        val metrics = config.metrics[0] as KitMetrics.Scrape
        assertThat(metrics.port).isEqualTo(9100)
        assertThat(metrics.path).isEqualTo("/metrics")
    }

    @Test
    fun `parses scrape metrics with job field`() {
        val config =
            parse(
                """
                name: tidb
                metrics:
                  - type: scrape
                    port: 31080
                    path: /metrics
                    job: tidb-sql
                  - type: scrape
                    port: 32180
                    path: /metrics
                    job: tikv
                """.trimIndent(),
            )
        assertThat(config.metrics).hasSize(2)
        val first = config.metrics[0] as KitMetrics.Scrape
        assertThat(first.port).isEqualTo(31080)
        assertThat(first.job).isEqualTo("tidb-sql")
        val second = config.metrics[1] as KitMetrics.Scrape
        assertThat(second.port).isEqualTo(32180)
        assertThat(second.job).isEqualTo("tikv")
    }

    @Test
    fun `scrape job field defaults to empty string`() {
        val config =
            parse(
                """
                name: clickhouse
                metrics:
                  - type: scrape
                    port: 9363
                """.trimIndent(),
            )
        val metrics = config.metrics[0] as KitMetrics.Scrape
        assertThat(metrics.job).isEmpty()
    }

    @Test
    fun `parses scrape pod-selector for pod discovery`() {
        val config =
            parse(
                """
                name: tidb
                metrics:
                  - type: scrape
                    job: tikv
                    pod-selector: "app.kubernetes.io/component=tikv,app.kubernetes.io/instance=tidb"
                    port: 20180
                """.trimIndent(),
            )
        val metrics = config.metrics[0] as KitMetrics.Scrape
        assertThat(metrics.podSelector).isEqualTo("app.kubernetes.io/component=tikv,app.kubernetes.io/instance=tidb")
    }

    @Test
    fun `scrape pod-selector defaults to empty string`() {
        val config =
            parse(
                """
                name: clickhouse
                metrics:
                  - type: scrape
                    port: 9363
                """.trimIndent(),
            )
        val metrics = config.metrics[0] as KitMetrics.Scrape
        assertThat(metrics.podSelector).isEmpty()
    }

    @Test
    fun `parses java-agent metrics`() {
        val config =
            parse(
                """
                name: presto
                metrics:
                  - type: java-agent
                    service-name: presto
                """.trimIndent(),
            )
        assertThat(config.metrics).hasSize(1)
        val metrics = config.metrics[0] as KitMetrics.JavaAgent
        assertThat(metrics.serviceName).isEqualTo("presto")
    }

    @Test
    fun `parses helm-native metrics`() {
        val config =
            parse(
                """
                name: mydb
                metrics:
                  - type: helm-native
                """.trimIndent(),
            )
        assertThat(config.metrics).hasSize(1)
        assertThat(config.metrics[0]).isEqualTo(KitMetrics.HelmNative)
    }

    @Test
    fun `metrics defaults to empty list when not declared`() {
        val config = parse("name: mydb")
        assertThat(config.metrics).isEmpty()
    }

    @Test
    fun `parses backup and restore phases`() {
        val yaml =
            """
            name: clickhouse
            backup:
              - type: shell
                script: |
                  kubectl exec mypod -- clickhouse-client --query "BACKUP DATABASE default TO Disk('s3_backup', '${"$"}{BACKUP_NAME}/')"
            restore:
              - type: shell
                script: |
                  kubectl exec mypod -- clickhouse-client --query "RESTORE DATABASE default FROM Disk('s3_backup', '${"$"}{BACKUP_NAME}/')"
            """.trimIndent()
        val config = parse(yaml)
        assertThat(config.backup).hasSize(1)
        assertThat(config.restore).hasSize(1)
        assertThat(config.backup[0]).isInstanceOf(InstallStep.Shell::class.java)
        assertThat(config.restore[0]).isInstanceOf(InstallStep.Shell::class.java)
    }

    @Test
    fun `backup and restore default to empty lists`() {
        val config = parse("name: mydb")
        assertThat(config.backup).isEmpty()
        assertThat(config.restore).isEmpty()
    }

    @Test
    fun `dashboards list parses correctly`() {
        val config =
            parse(
                """
                name: mydb
                dashboards:
                  - path: dashboards/overview.json
                    name: Overview
                  - path: dashboards/detail.json
                """.trimIndent(),
            )
        assertThat(config.dashboards).hasSize(2)
        assertThat(config.dashboards[0].path).isEqualTo("dashboards/overview.json")
        assertThat(config.dashboards[0].name).isEqualTo("Overview")
        assertThat(config.dashboards[1].path).isEqualTo("dashboards/detail.json")
        assertThat(config.dashboards[1].name).isEmpty()
    }
}
