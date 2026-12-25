package com.rustyrazorblade.easydblab.commands.kit

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.services.DefaultKitCommandScanner
import com.rustyrazorblade.easydblab.services.InstallTemplateResolver
import com.rustyrazorblade.easydblab.services.KitArgSpec
import com.rustyrazorblade.easydblab.services.KitCapability
import com.rustyrazorblade.easydblab.services.KitCommandScanner
import com.rustyrazorblade.easydblab.services.KitCommandSpec
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitEndpoint
import com.rustyrazorblade.easydblab.services.KitSourcesProvider
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * Tests for KitInfo command — verifies that kit metadata is correctly read
 * from built-in kit.yaml files and formatted into user-readable output.
 *
 * Rendering tests call buildInfoText() and buildCommandList() directly, since
 * KitInfo is a read-only display command that uses println() with no associated
 * events. The command-execution tests run execute() against a real
 * ClusterStateManager to cover the in-workspace / no-workspace decision.
 *
 * Behavior tests (command listing, ordering, annotations) use synthetic KitConfig
 * data so they are not coupled to the contents of any specific kit.
 */
class KitInfoTest : BaseKoinTest() {
    private val stateFile by lazy { context.workspaceFile(CLUSTER_STATE) }

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single { TemplateService(get()) }
                single { KitSourcesProvider(get()) }
                single { InstallTemplateResolver(get(), get()) }
                single<KitCommandScanner> { DefaultKitCommandScanner() }
            },
        )

    private fun runKitInfo(kitName: String): String {
        val stdout = ByteArrayOutputStream()
        val originalOut = System.out
        System.setOut(PrintStream(stdout))
        try {
            KitInfo().apply { this.kitName = kitName }.execute()
        } finally {
            System.setOut(originalOut)
        }
        return stdout.toString()
    }

    private fun buildInfo(
        kitName: String,
        hosts: Map<ServerType, List<ClusterHost>> = emptyMap(),
    ): String {
        val resolver = getKoin().get<InstallTemplateResolver>()
        val source = resolver.resolve(kitName)
        val config = resolver.loadInstallConfig(source) ?: error("No kit.yaml for $kitName")
        val templateFiles = resolver.listTemplateFiles(source).map { it.name }
        return KitInfo.buildInfoText(config, templateFiles, hosts = hosts)
    }

    private val dbHosts =
        mapOf(
            ServerType.Database to
                listOf(
                    ClusterHost(
                        publicIp = "3.4.5.6",
                        privateIp = "10.0.2.1",
                        alias = "db0",
                        availabilityZone = "us-west-2a",
                        instanceId = "i-db0",
                    ),
                ),
        )

    // ── Command execution (the cluster-workspace decision in execute()) ─────

    @Test
    fun `kit info in a cluster workspace resolves endpoints to the node private IP`() {
        ClusterStateManager(stateFile, awsStateFormat()).replace(
            ClusterState(
                name = "test-cluster",
                initConfig = InitConfig(target = AwsInitConfig()),
                target = TestProfiles.awsTarget(),
                hosts = dbHosts,
            ),
        )

        assertThat(runKitInfo("memcached")).contains("10.0.2.1:31211")
    }

    @Test
    fun `kit info outside a cluster workspace lists bare ports`() {
        assertThat(stateFile).doesNotExist()

        val output = runKitInfo("memcached")

        assertThat(output).contains(":31211")
        assertThat(output).doesNotContain("10.0.2.1")
    }

    // ── Kit metadata (reads real kit files, no command-list assertions) ──────

    @Test
    fun `clickhouse info includes name version and type`() {
        val output = buildInfo("clickhouse")
        assertThat(output).contains("clickhouse")
        assertThat(output).contains("1.0.0")
        assertThat(output).contains("[db]")
    }

    @Test
    fun `clickhouse info lists configurable args with flags and defaults`() {
        val output = buildInfo("clickhouse")
        assertThat(output).contains("Args:")
        assertThat(output).contains("--version")
        assertThat(output).contains("--size")
        assertThat(output).contains("--replicas")
        assertThat(output).contains("(default:")
    }

    @Test
    fun `clickhouse info lists exposed endpoints`() {
        val output = buildInfo("clickhouse")
        assertThat(output).contains("Endpoints:")
        assertThat(output).contains("HTTP")
        assertThat(output).contains(":30123")
        assertThat(output).contains("Native")
        assertThat(output).contains(":30900")
    }

    @Test
    fun `neo4j info resolves Bolt and HTTP endpoints to the db node private IP`() {
        val output = buildInfo("neo4j", dbHosts)
        assertThat(output).contains("10.0.2.1:30687")
        assertThat(output).contains("http://10.0.2.1:30474")
    }

    @Test
    fun `an endpoint with an unknown node type is listed by its bare port`() {
        val config =
            KitConfig(
                name = "mykit",
                endpoints =
                    listOf(
                        KitEndpoint(name = "api", nodeType = "bogus", port = 31999, type = KitEndpoint.EndpointType.HTTP),
                    ),
            )

        val output = KitInfo.buildInfoText(config, emptyList(), hosts = dbHosts)

        assertThat(output).contains("api  bogus  :31999  http")
    }

    @Test
    fun `a pod-selector endpoint is never listed at a node, which may not run its pod`() {
        val config =
            KitConfig(
                name = "mykit",
                endpoints =
                    listOf(
                        KitEndpoint(
                            name = "api",
                            nodeType = "db",
                            port = 8080,
                            type = KitEndpoint.EndpointType.HTTP,
                            servingPodSelector = "app=mykit",
                        ),
                    ),
            )

        val output = KitInfo.buildInfoText(config, emptyList(), hosts = dbHosts)

        assertThat(output).contains("api  db  :8080  http  (on the node that runs its pod; see 'mykit status')")
        assertThat(output).doesNotContain("10.0.2.1")
    }

    @Test
    fun `presto info shows type and description`() {
        val output = buildInfo("presto")
        assertThat(output).contains("presto")
        assertThat(output).contains("[app]")
        assertThat(output).contains("Presto")
    }

    @Test
    fun `presto info shows post-workload hooks`() {
        val output = buildInfo("presto")
        assertThat(output).contains("Hooks:")
        assertThat(output).contains("post-workload-start")
        assertThat(output).contains("bin/update-catalogs.sh")
    }

    @Test
    fun `unknown kit name throws IllegalArgumentException`() {
        val resolver = getKoin().get<InstallTemplateResolver>()
        assertThatThrownBy { resolver.resolve("no-such-kit") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("no-such-kit")
    }

    // ── Command list behaviour (synthetic data, not tied to any specific kit) ─

    private val syntheticConfig = KitConfig(name = "mykit")
    private val syntheticScripts = setOf("start", "stop", "backup")

    @Test
    fun `commands section uses kit-prefixed invocations`() {
        val output = KitInfo.buildInfoText(syntheticConfig, listOf("bin/start.sh.template"))
        assertThat(output).contains("Commands:")
        assertThat(output).contains("mykit start")
    }

    @Test
    fun `status is always included in command list`() {
        // status has no bin script — it is provided by the kit runner for every installed kit
        val commands = KitInfo.buildCommandList(syntheticConfig, emptySet(), emptyList())
        assertThat(commands.map { it.first }).contains("status")
    }

    @Test
    fun `buildCommandList returns commands in alphabetical order`() {
        val commands = KitInfo.buildCommandList(syntheticConfig, syntheticScripts, listOf("sql" to "Execute SQL"))
        val names = commands.map { it.first }
        assertThat(names).isSortedAccordingTo(compareBy { it })
    }

    @Test
    fun `annotated commands appear in output with their description`() {
        val output =
            KitInfo.buildInfoText(
                syntheticConfig,
                emptyList(),
                listOf("sql" to "Execute SQL against the cluster"),
            )
        assertThat(output).contains("mykit sql")
        assertThat(output).contains("Execute SQL against the cluster")
    }

    @Test
    fun `annotated commands are absent when list is empty`() {
        val commands = KitInfo.buildCommandList(syntheticConfig, syntheticScripts, emptyList())
        assertThat(commands.map { it.first }).doesNotContain("sql")
    }

    @Test
    fun `known phase descriptions appear for lifecycle commands`() {
        val output = KitInfo.buildInfoText(syntheticConfig, listOf("bin/start.sh.template", "bin/stop.sh.template"))
        assertThat(output).contains("Start the workload")
        assertThat(output).contains("Stop the workload")
    }

    @Test
    fun `capability commands appear in command list`() {
        val config = KitConfig(name = "mykit", capabilities = listOf(KitCapability(type = "sql")))
        val commands = KitInfo.buildCommandList(config, emptySet(), emptyList())
        val entry = commands.find { it.first == "sql" }
        assertThat(entry).isNotNull
        assertThat(entry!!.second).isEqualTo("Execute SQL against mykit")
    }

    @Test
    fun nonCommandCapabilityListed() {
        val config =
            KitConfig(
                name = "mykit",
                capabilities = listOf(KitCapability(type = "temporal"), KitCapability(type = "sql")),
            )

        val commands = KitInfo.buildCommandList(config, emptySet(), emptyList())
        val output = KitInfo.buildInfoText(config, emptyList())

        assertThat(commands.map { it.first }).contains("sql").doesNotContain("temporal")
        assertThat(output).contains("Capabilities:\n  temporal\n  sql")
    }

    @Test
    fun `capability commands absent when capabilities list is empty`() {
        val commands = KitInfo.buildCommandList(syntheticConfig, syntheticScripts, emptyList())
        assertThat(commands.map { it.first }).doesNotContain("sql")
    }

    @Test
    fun `unknown script commands fall back to (script) label`() {
        val commands = KitInfo.buildCommandList(syntheticConfig, setOf("custom-export"), emptyList())
        val customEntry = commands.find { it.first == "custom-export" }
        assertThat(customEntry).isNotNull
        assertThat(customEntry!!.second).isEqualTo("(script)")
    }

    // ── Command args (kit-command-args: "kit info lists command args") ─────

    private val startArgsConfig =
        KitConfig(
            name = "mykit",
            args = listOf(KitArgSpec(flag = "--size", variable = "STORAGE_SIZE", default = "10Gi")),
            commands =
                mapOf(
                    "start" to
                        KitCommandSpec(
                            args =
                                listOf(
                                    KitArgSpec(flag = "--log-level", variable = "LOG_LEVEL", description = "Log level", default = "info"),
                                    KitArgSpec(flag = "--env", variable = "EXTRA_ENV", description = "Extra setting", repeatable = true),
                                ),
                        ),
                ),
        )

    @Test
    fun `start args are listed under start with flag, variable, description and default`() {
        val lines = KitInfo.buildInfoText(startArgsConfig, emptyList()).lines()
        val start = lines.indexOfFirst { it.trim() == "start:" }
        val logLevel = lines.indexOfFirst { "--log-level" in it }

        assertThat(start).isGreaterThan(lines.indexOfFirst { "--size" in it })
        assertThat(logLevel).isGreaterThan(start)
        assertThat(lines[logLevel]).contains("LOG_LEVEL", "Log level", "(default: info)")
    }

    @Test
    fun `a repeatable command arg is marked repeatable`() {
        val env = KitInfo.buildInfoText(startArgsConfig, emptyList()).lines().single { "--env" in it }

        assertThat(env).contains("EXTRA_ENV", "Extra setting", "[repeatable]")
    }
}
