package com.rustyrazorblade.easydblab.kits

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.SharedK3s
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.services.InstallStep
import com.rustyrazorblade.easydblab.services.withKitName
import io.fabric8.kubernetes.api.model.ConfigMap
import io.fabric8.kubernetes.api.model.Container
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.api.model.Service
import io.fabric8.kubernetes.api.model.apps.Deployment
import io.fabric8.kubernetes.api.model.batch.v1.Job
import io.fabric8.kubernetes.client.dsl.FieldValidateable
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.MountableFile
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Renders the Temporal kit's values with its own `lib/render-values.sh` for each persistence and
 * visibility pairing, then runs `helm template` on the pinned chart (temporal/temporal 1.10.0) in a
 * helm container, and checks what the chart makes of them: the datastore drivers in the server
 * config, the schema Job's commands and limits, the OpenSearch signing env, the metrics listener and
 * the node selectors. `helm template` parses the rendered file, so a fragment that breaks the YAML
 * fails here, where the shell test's grep would not notice. The interpolated NodePort manifest goes
 * to a real K3s API server as a strict server-side dry run.
 */
class TemporalKitIntegrationTest : BaseKoinTest() {
    private val kit by lazy {
        BuiltinKitFixture(
            "temporal",
            TemplateService(ClusterStateManager(File(tempDir, "state.json"), awsStateFormat())),
        )
    }

    /** A persistence and visibility pairing, with the kit-ref vars the CLI resolves for it. */
    enum class Mode(
        val instance: String,
        val env: Map<String, String>,
    ) {
        PG_TARGET(
            "temporal-postgres",
            PG_TARGET_VARS,
        ),
        CQL_WITH_PG_VISIBILITY(
            "temporal-cassandra",
            BUILTIN_CQL_VARS + PG_VISIBILITY_VARS,
        ),
        KIT_CQL_WITH_PG_VISIBILITY(
            "temporal-ferrosa",
            KIT_CQL_VARS + PG_VISIBILITY_VARS,
        ),
        CQL_WITH_SIGNED_OPENSEARCH(
            "temporal-cassandra",
            BUILTIN_CQL_VARS +
                mapOf(
                    "VISIBILITY" to "opensearch",
                    "VISIBILITY_OPENSEARCH_URL" to "https://vpc-test.example.com:443",
                    "VISIBILITY_OPENSEARCH_SIGNING" to "aws-sigv4",
                    "VISIBILITY_OPENSEARCH_REGION" to "us-west-2",
                ),
        ),
        PG_WITH_KIT_OPENSEARCH(
            "temporal-postgres",
            PG_TARGET_VARS +
                mapOf(
                    "VISIBILITY" to "opensearch-kit",
                    "VISIBILITY_OPENSEARCH_URL" to "http://10.0.1.20:30920",
                ),
        ),
    }

    /** The start phase's helm step: the test renders the chart and version kit.yaml pins. */
    private val helmStep: InstallStep.Helm
        get() =
            kit.config.start
                .filterIsInstance<InstallStep.Helm>()
                .single()

    /** Writes this mode's values file with the kit's script, exactly as the `start` shell step runs it. */
    private fun renderValues(mode: Mode): File {
        val kitDir = File(tempDir, "kit-${mode.name}").apply { mkdirs() }
        for (file in KIT_FILES) {
            File(kitDir, file).apply { parentFile.mkdirs() }.writeText(kit.resource(file))
        }
        val lib = File(tempDir, "edl-kit-lib.sh")
        lib.writeText(classpathText(KIT_LIB_RESOURCE))
        val process =
            ProcessBuilder("bash", "lib/render-values.sh")
                .directory(kitDir)
                .redirectErrorStream(true)
                .apply {
                    environment().clear()
                    environment().putAll(
                        mapOf(
                            "PATH" to System.getenv("PATH"),
                            "EDL_KIT_LIB" to lib.absolutePath,
                            "KIT_NAME" to mode.instance,
                            "PERSISTENCE" to "auto",
                            "HISTORY_SHARDS" to "512",
                        ) + mode.env,
                    )
                }.start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(SCRIPT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "render-values.sh did not finish: $output" }
        check(process.exitValue() == 0) { "render-values.sh failed for $mode: $output" }
        return File(kitDir, "values.generated.yaml")
    }

    /** Renders the chart with this mode's values and parses every object it would install, hooks included. */
    private fun template(mode: Mode): List<HasMetadata> {
        val values = renderValues(mode)
        val inContainer = "/work/${mode.name}.yaml"
        helm.copyFileToContainer(MountableFile.forHostPath(values.absolutePath), inContainer)
        val result =
            helm.execInContainer(
                "helm",
                "template",
                mode.instance,
                helmStep.chart,
                "--version",
                checkNotNull(helmStep.version) { "the helm step pins no chart version" },
                "--namespace",
                "default",
                "-f",
                inContainer,
            )
        check(result.exitCode == 0) { "helm template failed for $mode: ${result.stderr}" }
        return parseManifests(result.stdout)
    }

    private fun List<HasMetadata>.schemaJob(instance: String): Job =
        filterIsInstance<Job>().single { it.metadata.name.startsWith("$instance-schema") }

    private fun Job.initContainer(name: String): Container =
        spec.template.spec.initContainers
            .single { it.name == name }

    private fun Container.env(name: String): String? = env.singleOrNull { it.name == name }?.value

    /** The server config the chart renders from `server.config.persistence`. */
    private fun List<HasMetadata>.serverConfig(instance: String): String =
        filterIsInstance<ConfigMap>().single { it.metadata.name == "$instance-config" }.data.getValue("config_template.yaml")

    @ParameterizedTest
    @EnumSource(Mode::class)
    fun `every Deployment and the schema Job run on app nodes, and the Job is bounded`(mode: Mode) {
        val objects = template(mode)
        val deployments = objects.filterIsInstance<Deployment>()
        val job = objects.schemaJob(mode.instance)

        assertThat(deployments.map { it.metadata.name }).containsExactlyInAnyOrder(
            "${mode.instance}-frontend",
            "${mode.instance}-history",
            "${mode.instance}-matching",
            "${mode.instance}-worker",
            "${mode.instance}-web",
            "${mode.instance}-admintools",
        )
        assertThat(deployments + job).allSatisfy { obj ->
            val pod = if (obj is Deployment) obj.spec.template.spec else (obj as Job).spec.template.spec
            assertThat(pod.nodeSelector).describedAs(obj.metadata.name).isEqualTo(mapOf("type" to "app"))
        }
        assertThat(job.spec.backoffLimit).isEqualTo(100)
        assertThat(job.spec.activeDeadlineSeconds).isEqualTo(840L)
        // The schema runs before anything else installs; helm --wait covers it as a hook.
        assertThat(job.metadata.annotations).containsEntry("helm.sh/hook", "pre-install,pre-upgrade")
        assertThat(objects.serverConfig(mode.instance))
            .contains("listenAddress: 0.0.0.0:9090")
            .contains("timerType: histogram")
            .contains("numHistoryShards: 512")
    }

    @Test
    fun `a postgres target creates and migrates both SQL databases on the target`() {
        val objects = template(Mode.PG_TARGET)
        val job = objects.schemaJob(Mode.PG_TARGET.instance)

        for (store in listOf("default", "visibility")) {
            val create = job.initContainer("create-$store-store")
            assertThat(create.command).containsExactly("temporal-sql-tool", "create-database")
            assertThat(create.env("SQL_PLUGIN")).isEqualTo("postgres12")
            assertThat(create.env("SQL_HOST")).isEqualTo("10.0.1.5")
            assertThat(job.initContainer("manage-schema-$store-store").args.joinToString(" ")).contains("temporal-sql-tool")
        }
        assertThat(job.initContainer("create-default-store").env("SQL_DATABASE")).isEqualTo("temporal_postgres")
        assertThat(job.initContainer("create-visibility-store").env("SQL_DATABASE")).isEqualTo("temporal_postgres_visibility")
        assertThat(objects.serverConfig(Mode.PG_TARGET.instance))
            .contains("pluginName: postgres12")
            .doesNotContain("cassandra:")
            .doesNotContain("elasticsearch:")
    }

    @Test
    fun `a CQL target creates its keyspace with the replication factor and datacenter`() {
        val objects = template(Mode.CQL_WITH_PG_VISIBILITY)
        val job = objects.schemaJob(Mode.CQL_WITH_PG_VISIBILITY.instance)

        assertThat(job.initContainer("create-default-store").command).containsExactly(
            "temporal-cassandra-tool",
            "create",
            "-k",
            "temporal_cassandra",
            "--replication-factor",
            "2",
            "--datacenter",
            "us-west-2",
        )
        assertThat(job.initContainer("create-visibility-store").command).containsExactly("temporal-sql-tool", "create-database")
        assertThat(objects.serverConfig(Mode.CQL_WITH_PG_VISIBILITY.instance))
            .contains("hosts: 10.0.1.10,10.0.2.10")
            .contains("keyspace: temporal_cassandra")
            .contains("pluginName: postgres12")
    }

    /**
     * A kit's CQL endpoint is a NodePort, and its peers advertise pod addresses the NodePort does
     * not front, so the schema tool must not discover peers any more than the server does. The
     * built-in Cassandra serves 9042 on each db node, so its schema tool keeps peer discovery.
     */
    @Test
    fun `the schema Job skips peer discovery for a kit CQL target only`() {
        val kitJob = template(Mode.KIT_CQL_WITH_PG_VISIBILITY).schemaJob(Mode.KIT_CQL_WITH_PG_VISIBILITY.instance)
        for (name in listOf("create-default-store", "manage-schema-default-store")) {
            assertThat(kitJob.initContainer(name).env("CASSANDRA_DISABLE_INITIAL_HOST_LOOKUP"))
                .describedAs(name)
                .isEqualTo("true")
        }

        val builtinJob = template(Mode.CQL_WITH_PG_VISIBILITY).schemaJob(Mode.CQL_WITH_PG_VISIBILITY.instance)
        assertThat(builtinJob.initContainer("manage-schema-default-store").env.map { it.name })
            .doesNotContain("CASSANDRA_DISABLE_INITIAL_HOST_LOOKUP")
    }

    @Test
    fun `a signed OpenSearch visibility store gets the AWS env and an index, not a create step`() {
        val objects = template(Mode.CQL_WITH_SIGNED_OPENSEARCH)
        val job = objects.schemaJob(Mode.CQL_WITH_SIGNED_OPENSEARCH.instance)
        val manage = job.initContainer("manage-schema-visibility-store")

        assertThat(
            job.spec.template.spec.initContainers
                .map { it.name },
        ).doesNotContain("create-visibility-store")
        assertThat(manage.args.joinToString(" ")).contains("temporal-elasticsearch-tool")
        assertThat(manage.env("ES_SCHEME")).isEqualTo("https")
        assertThat(manage.env("ES_HOST")).isEqualTo("vpc-test.example.com")
        assertThat(manage.env("ES_PORT")).isEqualTo("443")
        assertThat(manage.env("ES_VISIBILITY_INDEX")).isEqualTo("temporal_cassandra_visibility")
        assertThat(manage.env("AWS_REGION")).isEqualTo("us-west-2")
        assertThat(manage.env.map { it.name }).contains("AWS_CREDENTIALS")
        assertThat(objects.serverConfig(Mode.CQL_WITH_SIGNED_OPENSEARCH.instance)).contains("aws-request-signing:")
    }

    @Test
    fun `an unsigned kit OpenSearch visibility store carries no AWS signing`() {
        val objects = template(Mode.PG_WITH_KIT_OPENSEARCH)
        val manage = objects.schemaJob(Mode.PG_WITH_KIT_OPENSEARCH.instance).initContainer("manage-schema-visibility-store")

        assertThat(manage.env("ES_SCHEME")).isEqualTo("http")
        assertThat(manage.env("ES_HOST")).isEqualTo("10.0.1.20")
        assertThat(manage.env("ES_PORT")).isEqualTo("30920")
        assertThat(manage.env.map { it.name }).doesNotContain("AWS_CREDENTIALS", "AWS_REGION")
        assertThat(objects.serverConfig(Mode.PG_WITH_KIT_OPENSEARCH.instance)).doesNotContain("aws-request-signing")
    }

    @Test
    fun `the API server accepts the NodePort Services start applies`() {
        val instance = "temporal-postgres"
        // The manifest step interpolates the file at start, as here.
        val services = parseManifests(withKitName(kit.resource("temporal-nodeport.yaml"), instance))

        assertThat(services.filterIsInstance<Service>().map { it.metadata.name })
            .containsExactlyInAnyOrder("$instance-frontend-np", "$instance-web-np")
        SharedK3s.client().use { client ->
            for (obj in services) {
                assertThatCode {
                    client
                        .resource(obj)
                        .dryRun()
                        .fieldValidation(FieldValidateable.Validation.STRICT)
                        .create()
                }.describedAs("${obj.kind}/${obj.metadata.name}").doesNotThrowAnyException()
            }
        }
    }

    companion object {
        /** The helm release the control node runs (packer/base/install/install_helm.sh). */
        private const val HELM_IMAGE = "alpine/helm:3.17.3"
        private const val CHART_REPO = "https://go.temporal.io/helm-charts"
        private const val SCRIPT_TIMEOUT_SECONDS = 60L
        private const val KIT_LIB_RESOURCE = "com/rustyrazorblade/easydblab/configuration/edl-kit-lib.sh"
        private val KIT_FILES =
            listOf(
                "lib/render-values.sh",
                "values/base.yaml",
                "values/sql.yaml",
                "values/cassandra.yaml",
                "values/opensearch.yaml",
            )

        private val PG_TARGET_VARS =
            mapOf(
                "TARGET" to "postgres",
                "TARGET_PG_HOST" to "10.0.1.5",
                "TARGET_PG_PORT" to "30432",
                "TARGET_PG_USER" to "postgres",
                "TARGET_PG_DATABASE" to "postgres",
            )
        private val PG_VISIBILITY_VARS =
            mapOf(
                "VISIBILITY" to "postgres",
                "VISIBILITY_PG_HOST" to "10.0.1.7",
                "VISIBILITY_PG_PORT" to "30432",
                "VISIBILITY_PG_USER" to "postgres",
                "VISIBILITY_PG_DATABASE" to "postgres",
            )
        private val KIT_CQL_VARS =
            mapOf(
                "TARGET" to "ferrosa",
                "TARGET_CQL_HOSTS" to "10.0.1.5,10.0.1.6",
                "TARGET_CQL_PORT" to "30942",
            )
        private val BUILTIN_CQL_VARS =
            mapOf(
                "TARGET" to "cassandra",
                "TARGET_CQL_HOSTS" to "10.0.1.10,10.0.2.10",
                "TARGET_CQL_PORT" to "9042",
                "TARGET_CQL_DATACENTER" to "us-west-2",
            )

        private lateinit var helm: GenericContainer<*>

        private fun classpathText(resource: String): String =
            TemporalKitIntegrationTest::class.java.classLoader
                .getResourceAsStream(resource)
                ?.bufferedReader()
                ?.readText()
                ?: error("$resource is not on the classpath")

        /** One helm container for the class, with the chart repo added once; each test only templates. */
        @JvmStatic
        @BeforeAll
        fun startHelm() {
            helm =
                GenericContainer(HELM_IMAGE)
                    .withCreateContainerCmdModifier { it.withEntrypoint("sleep") }
                    .withCommand("3600")
            helm.start()
            val add = helm.execInContainer("helm", "repo", "add", "temporal", CHART_REPO)
            check(add.exitCode == 0) { "helm repo add failed: ${add.stderr}" }
        }

        @JvmStatic
        @AfterAll
        fun stopHelm() {
            helm.stop()
        }
    }
}
