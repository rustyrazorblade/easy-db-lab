package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.Constants
import com.rustyrazorblade.easydblab.Context
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.services.InstallStep
import com.rustyrazorblade.easydblab.services.InstallTemplateResolver
import com.rustyrazorblade.easydblab.services.KitArgSpec
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.TemplateService
import com.rustyrazorblade.easydblab.services.TemplateVariables
import com.rustyrazorblade.easydblab.services.WorkloadStepExecutor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

/**
 * Tests that KitInstallCommand creates the right directory name based on kit-ref args.
 */
class KitInstallCommandTest : BaseKoinTest() {
    private val mockClusterStateManager: ClusterStateManager = mock()
    private val mockResolver: InstallTemplateResolver = mock()

    @TempDir
    lateinit var templateDir: File

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<ClusterStateManager> { mockClusterStateManager }
                single { TemplateService(get(), get()) }
                single<InstallTemplateResolver> { mockResolver }
                single { WorkloadStepExecutor(mock(), mock(), mock(), get(), get()) }
            },
        )

    private val clusterState =
        ClusterState(
            name = "test-cluster",
            versions = mutableMapOf(),
            s3Bucket = "test-bucket",
            initConfig = InitConfig(region = "us-west-2", name = "test-cluster"),
            hosts =
                mapOf(
                    ServerType.Control to listOf(ClusterHost("1.2.3.4", "10.0.0.1", "control0", "us-west-2a", "i-ctrl")),
                    ServerType.Stress to listOf(ClusterHost("2.3.4.5", "10.0.1.1", "app0", "us-west-2a", "i-app0")),
                    ServerType.Cassandra to listOf(ClusterHost("3.4.5.6", "10.0.2.1", "db0", "us-west-2a", "i-db0")),
                ),
        )

    private val sysbenchConfig =
        KitConfig(
            name = "sysbench",
            type = null,
            args =
                listOf(
                    KitArgSpec(
                        flag = "--target",
                        variable = "TARGET",
                        type = KitArgSpec.ArgType.KIT_REF,
                    ),
                ),
        )

    private lateinit var factory: KitInstallCommandFactory
    private lateinit var source: InstallTemplateResolver.TemplateSource.Directory
    private lateinit var workingDir: File

    @BeforeEach
    fun setup() {
        workingDir = get<Context>().workingDirectory
        whenever(mockClusterStateManager.load()).thenReturn(clusterState)
        whenever(mockResolver.listTemplateFiles(org.mockito.kotlin.any())).thenReturn(emptyList())
        whenever(mockResolver.readInstallYamlContent(org.mockito.kotlin.any())).thenReturn(null)
        val templateVars = TemplateVariables.from(state = clusterState, kitName = "", storageSize = "").toMap()
        factory = KitInstallCommandFactory(templateVars)
        source = InstallTemplateResolver.TemplateSource.Directory(templateDir)
    }

    private fun buildAndRun(
        config: KitConfig,
        argValues: Map<String, String>,
    ) {
        val cl = factory.build(config, source)
        val cmd = cl.commandSpec.userObject() as KitInstallCommand
        argValues.forEach { (k, v) -> cmd.argValues[k] = v }
        cmd.execute()
    }

    @Test
    fun `kit without kit-ref arg creates directory named after kit`() {
        val config = KitConfig(name = "mydb", type = null)
        buildAndRun(config, emptyMap())
        assertThat(File(workingDir, "mydb")).isDirectory()
    }

    @Test
    fun `kit with kit-ref arg creates directory named kit-target`() {
        buildAndRun(sysbenchConfig, mapOf("TARGET" to "clickhouse"))
        assertThat(File(workingDir, "sysbench-clickhouse")).isDirectory()
        assertThat(File(workingDir, "sysbench")).doesNotExist()
    }

    @Test
    fun `two installs with different targets create separate directories`() {
        buildAndRun(sysbenchConfig, mapOf("TARGET" to "clickhouse"))
        buildAndRun(sysbenchConfig, mapOf("TARGET" to "mysql"))
        assertThat(File(workingDir, "sysbench-clickhouse")).isDirectory()
        assertThat(File(workingDir, "sysbench-mysql")).isDirectory()
    }

    @Test
    fun `kit-ref with capability passes when target has that capability`() {
        val benchConfig =
            KitConfig(
                name = "sysbench",
                type = null,
                args =
                    listOf(
                        KitArgSpec(flag = "--target", variable = "TARGET", type = KitArgSpec.ArgType.KIT_REF, capability = "sql"),
                    ),
            )
        // Write a target kit with the sql capability
        val targetDir = File(workingDir, "tidb").also { it.mkdirs() }
        File(targetDir, "kit.yaml").writeText(
            """
            name: tidb
            capabilities:
              - type: sql
                user: root
            """.trimIndent(),
        )

        buildAndRun(benchConfig, mapOf("TARGET" to "tidb"))
        assertThat(File(workingDir, "sysbench-tidb")).isDirectory()
    }

    @Test
    fun `kit-ref with capability fails when target lacks that capability`() {
        val benchConfig =
            KitConfig(
                name = "sysbench",
                type = null,
                args =
                    listOf(
                        KitArgSpec(flag = "--target", variable = "TARGET", type = KitArgSpec.ArgType.KIT_REF, capability = "sql"),
                    ),
            )
        val targetDir = File(workingDir, "presto").also { it.mkdirs() }
        File(targetDir, "kit.yaml").writeText("name: presto\n")

        assertThatThrownBy { buildAndRun(benchConfig, mapOf("TARGET" to "presto")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("sql")
            .hasMessageContaining("presto")
    }

    private val extensionsYaml =
        """
        extensions:
          duckdb:
            description: "DuckDB"
            image: "ghcr.io/duckdb/pg_duckdb:pg__PG_MAJOR__"
            shared_preload_libraries:
              - pg_duckdb
            create_extensions:
              - pg_duckdb
        """.trimIndent()

    private val postgresConfig =
        KitConfig(
            name = "postgres",
            type = null,
            args =
                listOf(
                    KitArgSpec(flag = "--version", variable = "POSTGRES_VERSION", type = KitArgSpec.ArgType.STRING, default = "17"),
                    KitArgSpec(flag = "--extension", variable = "EXTENSION", type = KitArgSpec.ArgType.EXTENSION, default = ""),
                ),
        )

    @Test
    fun `extension arg creates directory named kit-extension`() {
        File(templateDir, "extensions.yaml").writeText(extensionsYaml)
        buildAndRun(postgresConfig, mapOf("POSTGRES_VERSION" to "17", "EXTENSION" to "duckdb"))
        assertThat(File(workingDir, "postgres-duckdb")).isDirectory()
        assertThat(File(workingDir, "postgres")).doesNotExist()
    }

    @Test
    fun `no extension arg creates directory named after kit`() {
        File(templateDir, "extensions.yaml").writeText(extensionsYaml)
        buildAndRun(postgresConfig, mapOf("POSTGRES_VERSION" to "17"))
        assertThat(File(workingDir, "postgres")).isDirectory()
    }

    @Test
    fun `extension arg bakes IMAGE into resolved args`() {
        File(templateDir, "extensions.yaml").writeText(extensionsYaml)
        buildAndRun(postgresConfig, mapOf("POSTGRES_VERSION" to "17", "EXTENSION" to "duckdb"))
        val resolvedArgs =
            File(workingDir, "postgres-duckdb/${Constants.Kit.RESOLVED_ARGS_FILE}")
                .readLines()
                .associate { it.substringBefore('=') to it.substringAfter('=') }
        assertThat(resolvedArgs["IMAGE"]).isEqualTo("ghcr.io/duckdb/pg_duckdb:pg17")
    }

    @Test
    fun `no extension bakes default IMAGE into resolved args`() {
        File(templateDir, "extensions.yaml").writeText(extensionsYaml)
        buildAndRun(postgresConfig, mapOf("POSTGRES_VERSION" to "17"))
        val resolvedArgs =
            File(workingDir, "postgres/${Constants.Kit.RESOLVED_ARGS_FILE}")
                .readLines()
                .associate { it.substringBefore('=') to it.substringAfter('=') }
        assertThat(resolvedArgs["IMAGE"]).isEqualTo("ghcr.io/cloudnative-pg/postgresql:17")
    }

    @Test
    fun `kit-ref fails when target kit is not installed`() {
        val benchConfig =
            KitConfig(
                name = "sysbench",
                type = null,
                args =
                    listOf(
                        KitArgSpec(flag = "--target", variable = "TARGET", type = KitArgSpec.ArgType.KIT_REF, capability = "sql"),
                    ),
            )

        assertThatThrownBy { buildAndRun(benchConfig, mapOf("TARGET" to "doesnotexist")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("doesnotexist")
            .hasMessageContaining("not installed")
    }

    @Test
    fun `resolved args omit STORAGE_SIZE for a kit that declares no storage arg`() {
        val config =
            KitConfig(
                name = "cache",
                type = null,
                args = listOf(KitArgSpec(flag = "--memory", variable = "MEMORY_MB", type = KitArgSpec.ArgType.INT, default = "1024")),
            )

        buildAndRun(config, emptyMap())

        assertThat(resolvedArgs("cache"))
            .containsEntry("MEMORY_MB", "1024")
            .doesNotContainKey("STORAGE_SIZE")
    }

    @Test
    fun `resolved args keep the STORAGE_SIZE a kit declares`() {
        val config =
            KitConfig(
                name = "store",
                type = null,
                args = listOf(KitArgSpec(flag = "--size", variable = "STORAGE_SIZE", type = KitArgSpec.ArgType.STRING, default = "10Ti")),
            )

        buildAndRun(config, mapOf("STORAGE_SIZE" to "100Gi"))

        assertThat(resolvedArgs("store")).containsEntry("STORAGE_SIZE", "100Gi")
    }

    @Test
    fun `a failed install step exits non-zero and removes the kit directory instead of throwing`() {
        val config = KitConfig(name = "broken", type = null, install = listOf(InstallStep.Shell("exit 2")))
        val cmd = factory.build(config, source).commandSpec.userObject() as KitInstallCommand

        val exitCode = cmd.call()

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(File(workingDir, "broken")).doesNotExist()
    }

    private fun writeWorkspaceKubeconfig() {
        File(workingDir, Constants.K3s.LOCAL_KUBECONFIG).writeText(
            """
            apiVersion: v1
            kind: Config
            clusters:
              - name: default
                cluster:
                  server: https://10.0.0.1:6443
            contexts:
              - name: default
                context:
                  cluster: default
                  user: default
            current-context: default
            users:
              - name: default
                user:
                  token: abc123
            """.trimIndent() + "\n",
        )
    }

    @Test
    fun `install shell step KUBECONFIG points at a proxied temp kubeconfig when a SOCKS port is published`() {
        writeWorkspaceKubeconfig()
        val kubeconfigPathFile = File(workingDir, "kubeconfig-path.txt")
        val kubeconfigCopy = File(workingDir, "kubeconfig-seen.txt")
        // Capture the path and the content while the temp kubeconfig still exists.
        val script =
            """
            echo "${'$'}KUBECONFIG" > "${kubeconfigPathFile.absolutePath}"
            cat "${'$'}KUBECONFIG" > "${kubeconfigCopy.absolutePath}"
            """.trimIndent()
        val config = KitConfig(name = "mydb", type = null, install = listOf(InstallStep.Shell(script)))
        val cmd = factory.build(config, source).commandSpec.userObject() as KitInstallCommand

        val exitCode =
            try {
                System.setProperty(Constants.Proxy.PORT_PROPERTY, "1080")
                cmd.call()
            } finally {
                System.clearProperty(Constants.Proxy.PORT_PROPERTY)
            }

        assertThat(exitCode).isZero()
        // KUBECONFIG points at the resolver's temp copy, which routes kubectl through the tunnel.
        assertThat(File(kubeconfigPathFile.readText().trim()).name).startsWith("edl-kubeconfig-proxy-")
        assertThat(kubeconfigCopy.readText()).contains("proxy-url").contains("socks5://127.0.0.1:1080")
        // The canonical workspace kubeconfig is never patched in place (fabric8 reads it).
        assertThat(File(workingDir, Constants.K3s.LOCAL_KUBECONFIG).readText()).doesNotContain("proxy-url")
    }

    @Test
    fun `install shell step KUBECONFIG points at the workspace kubeconfig when no SOCKS port is published`() {
        writeWorkspaceKubeconfig()
        val kubeconfigPathFile = File(workingDir, "kubeconfig-path.txt")
        val script = """echo "${'$'}KUBECONFIG" > "${kubeconfigPathFile.absolutePath}""""
        val config = KitConfig(name = "mydb", type = null, install = listOf(InstallStep.Shell(script)))
        val cmd = factory.build(config, source).commandSpec.userObject() as KitInstallCommand

        System.clearProperty(Constants.Proxy.PORT_PROPERTY)
        val exitCode = cmd.call()

        assertThat(exitCode).isZero()
        assertThat(kubeconfigPathFile.readText().trim())
            .isEqualTo(File(workingDir, Constants.K3s.LOCAL_KUBECONFIG).absolutePath)
    }

    private fun resolvedArgs(kitDir: String): Map<String, String> =
        File(workingDir, "$kitDir/${Constants.Kit.RESOLVED_ARGS_FILE}")
            .readLines()
            .filter { it.isNotBlank() }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
}
