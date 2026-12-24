package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.configuration.sidecar.SidecarManifestBuilder
import com.rustyrazorblade.easydblab.configuration.stress.StressCluster
import com.rustyrazorblade.easydblab.configuration.stress.StressJobConfig
import com.rustyrazorblade.easydblab.configuration.stress.StressJobManifestBuilder
import io.fabric8.kubernetes.api.model.EnvVar
import io.fabric8.kubernetes.api.model.PodTemplateSpec
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * The invariant every pod the tool runs the Pyroscope Java agent in must hold, checked over each such
 * pod template rather than one builder at a time: the agent's profiles carry `profiler=asprof` and
 * `hostname` from a variable the pod sets from `spec.nodeName` before the agent's options, and the pod
 * carries `easydblab/profile-service` with the agent's application name, so Alloy's eBPF profiler
 * gives the pod the same `service_name`.
 */
class JavaAgentPodLabelsTest : BaseKoinTest() {
    private companion object {
        const val PROFILE_SERVICE_LABEL = "easydblab/profile-service"
        val NODE_VARIABLE = Regex("""^\$\(([A-Z0-9_]+)\)$""")
    }

    override fun additionalTestModules(): List<Module> =
        listOf(
            module { single { TemplateService(get()) } },
        )

    private fun podTemplates(): Map<String, PodTemplateSpec> =
        mapOf(
            "stress" to
                StressJobManifestBuilder
                    .buildStressJob(
                        StressJobConfig(
                            jobName = "stress-labels",
                            image = "stress:test",
                            args = listOf("run", "KeyValue"),
                            contactPoints = "10.0.1.6",
                            tags = emptyMap(),
                            promPort = 9500,
                        ),
                        StressCluster(
                            region = "us-west-2",
                            controlNodeIp = "10.0.1.5",
                            clusterName = "test-labels",
                            tenant = "tenant",
                            telemetryRedirect = null,
                        ),
                    ).spec.template,
            "sidecar" to
                SidecarManifestBuilder(getKoin().get())
                    .buildDaemonSet("sidecar:test", "10.0.0.1", "test-labels", "tenant")
                    .spec.template,
        )

    /** The agent's `-Dname=value` system properties, from the env entry that loads the agent. */
    private fun agentProperties(agentEnv: EnvVar): Map<String, String> =
        agentEnv.value
            .split(" ")
            .filter { it.startsWith("-Dpyroscope.") }
            .associate { it.removePrefix("-D").substringBefore("=") to it.substringAfter("=") }

    @Test
    fun `every Java-agent pod names its profiler, its node and one service for both profilers`() {
        assertThat(podTemplates()).allSatisfy { _, template ->
            val container = template.spec.containers.single { c -> c.env.any { it.value.orEmpty().contains("pyroscope.jar") } }
            val agentEnv = container.env.single { it.value.orEmpty().contains("pyroscope.jar") }
            val properties = agentProperties(agentEnv)
            val labels =
                properties.getValue("pyroscope.labels").split(",").associate { it.substringBefore("=") to it.substringAfter("=") }

            assertThat(labels).containsEntry("profiler", "asprof")
            val nodeVariable = NODE_VARIABLE.find(labels.getValue("hostname"))?.groupValues?.get(1)
            assertThat(nodeVariable).describedAs("hostname is a \$(VAR) reference").isNotNull()
            val names = container.env.map { it.name }
            assertThat(names.indexOf(nodeVariable)).isGreaterThanOrEqualTo(0).isLessThan(names.indexOf(agentEnv.name))
            assertThat(
                container.env
                    .single { it.name == nodeVariable }
                    .valueFrom.fieldRef.fieldPath,
            ).isEqualTo("spec.nodeName")
            assertThat(template.metadata.labels)
                .containsEntry(PROFILE_SERVICE_LABEL, properties.getValue("pyroscope.application.name"))
        }
    }
}
