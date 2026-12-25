package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.commands.kit.Install
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.InMemoryObjectStore
import com.rustyrazorblade.easydblab.services.InstallTemplateResolver
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitProcessEnvironment
import com.rustyrazorblade.easydblab.services.NodeCommandFanOut
import com.rustyrazorblade.easydblab.services.ObjectStoreFiles
import com.rustyrazorblade.easydblab.services.WorkloadStepExecutor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import picocli.CommandLine
import java.io.File

/**
 * Tests that a packaged kit install refuses the ad-hoc options (`--from`, `--kit`, `--size`) given
 * to `kit install` before the kit name, which picocli would otherwise drop with no error (#1408).
 */
class KitInstallParentOptionsTest : BaseKoinTest() {
    private val mockResolver: InstallTemplateResolver = mock()

    @TempDir
    lateinit var templateDir: File

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single { TemplateService(get()) }
                single<InstallTemplateResolver> { mockResolver }
                single {
                    WorkloadStepExecutor(
                        mock(),
                        mock(),
                        mock(),
                        NodeCommandFanOut(get(), HostOperationsService(get())),
                        get(),
                        KitProcessEnvironment(ToolWrapperInstaller()),
                        ObjectStoreFiles(InMemoryObjectStore(), get()),
                    )
                }
            },
        )

    private val config = KitConfig(name = "mydb", type = null)

    private lateinit var workingDir: File
    private lateinit var installLine: CommandLine

    @BeforeEach
    fun setup() {
        workingDir = get<Context>().workingDirectory
        File(workingDir, Constants.K3s.LOCAL_KUBECONFIG).writeText("apiVersion: v1\nkind: Config\n")
        get<ClusterStateManager>().replace(ClusterState(name = "test-cluster"))
        whenever(mockResolver.listTemplateFiles(any())).thenReturn(emptyList())
        whenever(mockResolver.readInstallYamlContent(any())).thenReturn(null)
        val source = InstallTemplateResolver.TemplateSource.Directory(templateDir)
        installLine = CommandLine(Install())
        installLine.addSubcommand(config.name, KitInstallCommandFactory(emptyMap()).build(config, source))
    }

    /** The packaged kit command picocli selected for the last parse of [installLine]. */
    private fun parsedKitCommand(parseResult: CommandLine.ParseResult): KitInstallCommand =
        parseResult.subcommand().commandSpec().userObject() as KitInstallCommand

    @Test
    fun kitBeforePackagedKitNameIsRefusedAndWritesNothing() {
        val command = parsedKitCommand(installLine.parseArgs("--kit", "renamed", "mydb"))

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Options before the kit name (--kit)")
            .hasMessageContaining("easy-db-lab kit install mydb [options]")
            .hasMessageContaining("easy-db-lab kit install --from <template-dir> --kit <name> --size <size>")
        assertThat(File(workingDir, "renamed")).doesNotExist()
        assertThat(File(workingDir, "mydb")).doesNotExist()
    }

    @Test
    fun everyAdHocOptionBeforeTheNameIsNamed() {
        val command =
            parsedKitCommand(
                installLine.parseArgs("--from", templateDir.path, "--kit", "renamed", "--size", "10Gi", "mydb"),
            )

        assertThatThrownBy { command.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Options before the kit name (--from, --kit, --size)")
        assertThat(File(workingDir, "mydb")).doesNotExist()
    }

    @Test
    fun packagedKitNameAloneInstalls() {
        installLine.parseArgs("--kit", "renamed", "mydb")
        // A later parse with no ad-hoc option must not see the earlier one (the REPL reuses the tree).
        val command = parsedKitCommand(installLine.parseArgs("mydb"))

        command.execute()

        assertThat(File(workingDir, "mydb")).isDirectory()
    }
}
