package com.rustyrazorblade.easydblab.configuration.otel

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.kits.BuiltinKitFixture
import com.rustyrazorblade.easydblab.services.withKitName
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The OTel scrape job the Temporal kit's metrics block renders to.
 *
 * The kit scrapes four Deployments of one release with a single pod-discovered job: the instance pair keeps one Temporal instance's pods, and the component value is a keep regex that admits frontend, history, matching and worker (the web UI serves no metrics). The job is built from the real kit.yaml metrics block, with `${KIT_NAME}` filled in as `start` fills it.
 */
class TemporalKitScrapeTest : BaseKoinTest() {
    @Test
    fun temporalPodScrapeKeepsInstanceAndComponents() {
        val stateManager = getKoin().get<ClusterStateManager>()
        stateManager.replace(ClusterState(name = "test"))
        val templateService = TemplateService(stateManager)
        val kit = BuiltinKitFixture("temporal", templateService)
        val instance = "temporal-postgres"
        val scrape = kit.scrapeMetrics.single()
        val config =
            WorkloadScrapeConfig(
                kitName = instance,
                jobName = scrape.job.ifBlank { instance },
                port = scrape.port,
                path = scrape.path,
                podSelector = withKitName(scrape.podSelector, instance),
            )
        val configMap = OtelManifestBuilder(templateService).buildConfigMap(listOf(config))
        val yaml = checkNotNull(configMap.data["otel-collector-config.yaml"])

        assertThat(jobBlock(yaml, "$instance-$instance"))
            .contains("__meta_kubernetes_pod_label_app_kubernetes_io_instance")
            .contains("regex: \"$instance\"")
            .contains("__meta_kubernetes_pod_label_app_kubernetes_io_component")
            .contains("regex: \"frontend|history|matching|worker\"")
            .contains("\$\$1:9090")
            .contains("metrics_path: \"/metrics\"")
    }

    /** The lines of one rendered scrape job, up to the next job. */
    private fun jobBlock(
        yaml: String,
        jobName: String,
    ): String {
        val lines = yaml.lines()
        val start = lines.indexOfFirst { it.trim() == "- job_name: \"$jobName\"" }
        check(start >= 0) { "scrape job $jobName is not in the rendered config" }
        return lines
            .drop(start + 1)
            .takeWhile { !it.trim().startsWith("- job_name:") && it.startsWith("          ") }
            .joinToString("\n")
    }
}
