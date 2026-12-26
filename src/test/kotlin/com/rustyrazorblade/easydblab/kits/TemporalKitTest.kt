package com.rustyrazorblade.easydblab.kits

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.services.InstallStep
import com.rustyrazorblade.easydblab.services.KitArgSpec
import com.rustyrazorblade.easydblab.services.KitEndpoint
import com.rustyrazorblade.easydblab.services.KitRuntime
import com.rustyrazorblade.easydblab.services.KitType
import com.rustyrazorblade.easydblab.services.withKitName
import io.fabric8.kubernetes.api.model.Service
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.tuple
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Checks the built-in Temporal kit's `kit.yaml` (temporal-kit spec) through the production
 * decoder: the two kit-ref args and the prefixes the values script reads, the pinned Helm chart
 * and its wait, and the NodePort manifest that the start phase must interpolate. The values
 * rendering itself is covered by `src/test/shell/temporal-render-values.test.sh`.
 */
class TemporalKitTest : BaseKoinTest() {
    private val kit by lazy {
        BuiltinKitFixture(
            "temporal",
            TemplateService(ClusterStateManager(File(tempDir, "state.json"), awsStateFormat())),
        )
    }

    @Test
    fun parsesKitYaml() {
        val config = kit.config

        assertThat(config.type).isEqualTo(KitType.APP)
        assertThat(config.runtime?.type).isEqualTo(KitRuntime.RuntimeType.HELM)
        // Blank means the instance name, which is the release the helm step installs.
        assertThat(config.runtime?.release).isEmpty()
        // render-values.sh reads TARGET_* and VISIBILITY_*, so the prefixes are the contract.
        assertThat(config.kitRefArgs)
            .extracting({ it.flag }, { it.prefix }, { it.endpoints }, { it.endpointMatch }, { it.required })
            .containsExactly(
                tuple(
                    "--target",
                    "TARGET",
                    listOf(KitEndpoint.EndpointType.POSTGRESQL, KitEndpoint.EndpointType.CQL),
                    KitArgSpec.EndpointMatch.ANY,
                    true,
                ),
                tuple(
                    "--visibility",
                    "VISIBILITY",
                    listOf(KitEndpoint.EndpointType.POSTGRESQL, KitEndpoint.EndpointType.OPENSEARCH),
                    KitArgSpec.EndpointMatch.ANY,
                    false,
                ),
            )
        // The instance directory is named after the TARGET-prefixed arg: temporal-<target>.
        assertThat(config.targetPrefixedKitRefArg?.flag).isEqualTo("--target")
        assertThat(config.args.associate { it.variable to it.default })
            .containsEntry("HISTORY_SHARDS", "512")
            .containsEntry("PERSISTENCE", "auto")
        assertThat(config.endpoints)
            .extracting({ it.name }, { it.nodeType }, { it.port }, { it.type })
            .containsExactlyInAnyOrder(
                tuple("Frontend gRPC", "app", 30733, KitEndpoint.EndpointType.NATIVE),
                tuple("Web UI", "app", 30808, KitEndpoint.EndpointType.HTTP),
            )
        assertThat(config.capabilities.map { it.type }).containsExactly("temporal")
        // The capability marks what the kit serves; it registers no command.
        assertThat(config.capabilities.single().commandEntry("temporal")).isNull()
    }

    @Test
    fun helmStepPinsChartAndTimeout() {
        val helm =
            kit.config.start
                .filterIsInstance<InstallStep.Helm>()
                .single()

        assertThat(helm.chart).isEqualTo("temporal/temporal")
        assertThat(helm.version).isEqualTo("1.10.0")
        assertThat(helm.release).isEqualTo("\${KIT_NAME}")
        assertThat(helm.valuesFile).isEqualTo("values.generated.yaml")
        // The schema Job is a pre-install hook, so only --wait holds start until the schema exists.
        assertThat(helm.wait).isTrue()
        assertThat(helm.timeout).isEqualTo("15m")
        val repo =
            kit.config.install
                .filterIsInstance<InstallStep.HelmRepo>()
                .single()
        assertThat(repo.name).isEqualTo(helm.chart.substringBefore("/"))
    }

    @Test
    fun nodePortManifestIsAManifestStep() {
        val start = kit.config.start
        val manifest = start.filterIsInstance<InstallStep.Manifest>().single()

        assertThat(manifest.template).isEqualTo("temporal-nodeport.yaml")
        // A plain file is copied verbatim at install, so only the step can fill in ${KIT_NAME}.
        assertThat(manifest.interpolate).isTrue()
        assertThat(kit.resource(manifest.template)).contains("\${KIT_NAME}")
        // The app-node check and the preflight run before anything is written or applied, then
        // the values script, whose file the helm step reads, then the manifest.
        val scripts = start.take(2).map { (it as? InstallStep.Shell)?.script.orEmpty() }
        assertThat(scripts[0]).contains("edl_require_app_node", "lib/preflight.sh")
        assertThat(scripts[1]).contains("lib/render-values.sh")
        assertThat(start[2]).isSameAs(manifest)
        // A second start of the same instance is refused before the preflight runs.
        assertThat(kit.config.collisionCheck.guards("start")).isTrue()
        val stopped =
            kit.config.stop
                .filterIsInstance<InstallStep.Delete>()
                .map { it.name }
        assertThat(stopped).containsExactlyInAnyOrder("\${KIT_NAME}-frontend-np", "\${KIT_NAME}-web-np")
    }

    /**
     * The dashboard installs under the fixed kit uid, so a second `start` overwrites it instead of
     * adding a copy. The shared dashboard rules tests check its variables, filters and legends.
     */
    @Test
    fun dashboardInstallsUnderTheKitUid() {
        val path =
            kit.config.dashboards
                .single()
                .path
        val dashboard = Json.parseToJsonElement(kit.resource(path)).jsonObject

        assertThat(dashboard.getValue("uid").jsonPrimitive.content).isEqualTo("temporal-kit")
        val tags = dashboard.getValue("tags").jsonArray.map { it.jsonPrimitive.content }
        assertThat(tags).containsExactlyInAnyOrder("temporal", "kit")
    }

    /**
     * Each declared endpoint is served by a NodePort Service in `temporal-nodeport.yaml` that selects
     * the chart's pods for that component on its container port, so `endpoints` and status point at
     * a port that answers.
     */
    @Test
    fun endpointsMatchTheNodePortServices() {
        val instance = "temporal-postgres"
        val services =
            parseManifests(withKitName(kit.resource("temporal-nodeport.yaml"), instance))
                .filterIsInstance<Service>()
        val served =
            services.flatMap { service ->
                service.spec.ports.map { port ->
                    Triple(port.nodePort, service.spec.selector["app.kubernetes.io/component"], port.targetPort.intVal)
                }
            }

        assertThat(services).allSatisfy {
            assertThat(it.spec.type).isEqualTo("NodePort")
            assertThat(it.spec.selector).containsEntry("app.kubernetes.io/instance", instance)
        }
        assertThat(served).containsExactlyInAnyOrder(
            Triple(
                kit.config.endpoints
                    .single { it.name == "Frontend gRPC" }
                    .port,
                "frontend",
                7233,
            ),
            Triple(
                kit.config.endpoints
                    .single { it.name == "Web UI" }
                    .port,
                "web",
                8080,
            ),
        )
    }

    /**
     * `METRICS.md` documents every metric name in `metrics-catalog.json`, the live export it was
     * written from, so a re-export that adds a name fails here until the doc lists it.
     */
    @Test
    fun metricsMdMatchesCatalog() {
        val catalog = Json.parseToJsonElement(kit.resource("metrics-catalog.json")).jsonObject
        val names =
            catalog
                .getValue("series")
                .jsonArray
                .map {
                    it.jsonObject
                        .getValue("name")
                        .jsonPrimitive.content
                }.toSet()
        val doc = kit.resource("METRICS.md")

        assertThat(names).isNotEmpty
        assertThat(names.filterNot { doc.contains("`$it`") }).isEmpty()
    }
}
