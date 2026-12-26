package com.rustyrazorblade.easydblab.kits

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.services.InstallStep
import com.rustyrazorblade.easydblab.services.withKitName
import io.fabric8.kubernetes.api.model.Service
import io.fabric8.kubernetes.client.utils.Serialization
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Checks the built-in Temporal kit (temporal-kit spec) where its files must agree with each other
 * or with another kit: the instance name rule, the start order, the NodePort Services against the
 * endpoints and the stop step, the metrics doc against the catalog, and the SQL credentials
 * against the postgres kit. The values rendering itself is covered by
 * `src/test/shell/temporal-render-values.test.sh`.
 */
class TemporalKitTest : BaseKoinTest() {
    private val templateService by lazy {
        TemplateService(ClusterStateManager(File(tempDir, "state.json"), awsStateFormat()))
    }
    private val kit by lazy { BuiltinKitFixture("temporal", templateService) }
    private val postgres by lazy { BuiltinKitFixture("postgres", templateService) }

    /** The instance directory is named after the TARGET-prefixed arg: temporal-<target>. */
    @Test
    fun instanceIsNamedAfterTheTargetArg() {
        assertThat(kit.config.targetPrefixedKitRefArg?.flag).isEqualTo("--target")
    }

    @Test
    fun nodePortManifestIsAManifestStep() {
        val start = kit.config.start
        val manifest = start.filterIsInstance<InstallStep.Manifest>().single()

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
    }

    /** `stop` deletes exactly the Services the NodePort manifest creates, so none is left behind. */
    @Test
    fun stopDeletesTheNodePortServices() {
        val instance = "temporal-postgres"
        val manifest =
            kit.config.start
                .filterIsInstance<InstallStep.Manifest>()
                .single()
        val created =
            parseManifests(withKitName(kit.resource(manifest.template), instance))
                .filterIsInstance<Service>()
                .map { it.metadata.name }
        val stopped =
            kit.config.stop
                .filterIsInstance<InstallStep.Delete>()
                .filter { it.kind == "Service" }
                .map { withKitName(it.name, instance) }

        assertThat(created).isNotEmpty
        assertThat(stopped).containsExactlyInAnyOrderElementsOf(created)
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

    /**
     * The credentials `values/sql.yaml` sends are ones the postgres kit accepts.  The user comes from
     * the postgres kit's `sql` capability (render-values.sh fills the token from `*_PG_USER`), and
     * that user must be the owner the CNPG cluster creates from its credentials Secret.  The
     * password must be that Secret's password, so it is right even if the pg_hba trust goes away.
     */
    @Test
    fun sqlCredentialsAreThePostgresKitCredentials() {
        val documents =
            postgres
                .renderText("postgres-cluster.yaml.template", POSTGRES_INSTALL_ARGS)
                .split(Regex("(?m)^---\\s*$"))
                .map { Serialization.unmarshal(it, Map::class.java) }
        val cluster = documents.single { it["kind"] == "Cluster" }
        val initdb = cluster.dig("spec", "bootstrap", "initdb") as Map<*, *>
        val secret =
            documents.single {
                it["kind"] == "Secret" && it.dig("metadata", "name") == initdb.dig("secret", "name")
            }
        val sql = Serialization.unmarshal(kit.resource("values/sql.yaml"), Map::class.java)["sql"] as Map<*, *>

        val secretUser = secret.dig("stringData", "username")
        assertThat(initdb["owner"]).isEqualTo(secretUser)
        assertThat(
            postgres.config.capabilities
                .single { it.type == "sql" }
                .user,
        ).isEqualTo(secretUser)
        // The user is a token the values script fills from the capability, never a fixed name.
        assertThat(sql["user"] as String).matches("__[A-Z_]+__")
        assertThat(sql["password"]).isEqualTo(secret.dig("stringData", "password"))
    }

    /** Walks [path] through nested maps of a parsed manifest; null when a step is missing. */
    private fun Map<*, *>.dig(vararg path: String): Any? = path.fold(this as Any?) { node, key -> (node as? Map<*, *>)?.get(key) }

    companion object {
        /** What `kit install postgres` resolves at install time for the default image. */
        private val POSTGRES_INSTALL_ARGS =
            mapOf(
                "PG_MAJOR_VERSION" to "17",
                "IMAGE" to "ghcr.io/cloudnative-pg/postgresql:17",
                "POSTGRES_UID" to "26",
                "POSTGRES_GID" to "26",
                "SHARED_PRELOAD_LIBRARIES" to "''",
                "POST_INIT_SQL" to "[]",
            )
    }
}
