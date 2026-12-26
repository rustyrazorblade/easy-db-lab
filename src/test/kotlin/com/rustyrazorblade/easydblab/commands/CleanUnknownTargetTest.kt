package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.commands.kit.KitList
import com.rustyrazorblade.easydblab.commands.socks.SocksStop
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.proxy.DefaultProxyAvailability
import com.rustyrazorblade.easydblab.proxy.EnvScriptWriter
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.proxy.TunnelStopResult
import com.rustyrazorblade.easydblab.proxy.WorkspaceShellTools
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.InstallTemplateResolver
import com.rustyrazorblade.easydblab.services.KitSourcesProvider
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider
import com.rustyrazorblade.easydblab.services.RequirementCheckDeps
import com.rustyrazorblade.easydblab.services.WorkspaceTargetCheck
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File

/**
 * `clean` removes a workspace whose `state.json` names a target type this build does not register.
 *
 * `clean` is target-less, so the executor never decodes the state's target for it. Every other
 * command fails on such a workspace, before it runs, naming the type, and on a workspace of another
 * profile, naming both profiles. `socks stop`, also target-less, runs in a workspace of another
 * location, and `kit list` runs when the profile file does not read, where a command that needs the
 * target fails at the check naming the file. All run through the real executor, the real state
 * manager and the real profile store.
 */
class CleanUnknownTargetTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single { CommandFailureReporter(get(), emptyList()) }
                single<SocksProxyService> { socksProxyService }
                single { KitSourcesProvider(get()) }
                single { InstallTemplateResolver(get(), get()) }
            },
        )

    private lateinit var executor: DefaultCommandExecutor
    private val socksProxyService: SocksProxyService = mock()

    @BeforeEach
    fun writeUnknownTarget() {
        val manager = get<ClusterStateManager>()
        executor =
            DefaultCommandExecutor(
                context = context,
                clusterStateManager = manager,
                requirementCheckDeps =
                    RequirementCheckDeps(
                        profileStore = get<ProfileStore>(),
                        dockerClientProvider = mock(),
                        workspaceTarget =
                            WorkspaceTargetCheck(
                                manager,
                                get<ProfileStore>(),
                                get<ProfileAccess>(),
                                get<EventBus>(),
                                get(),
                                get(),
                            ) { context.activeProfile },
                        savedProfiles = getKoin().get(),
                        binding = get(),
                    ),
                resourceManager = mock<ResourceManager>(),
                eventBus = get<EventBus>(),
                proxyPreflight =
                    ProxyPreflight(
                        manager,
                        socksProxyService,
                        WorkspaceShellTools(ToolWrapperInstaller(), EnvScriptWriter(DirectSshRoute(22))),
                        context.workingDirectory,
                    ),
                proxyAvailability = DefaultProxyAvailability(),
                profileSetupProvider = ProfileSetupCommandProvider { error("profile setup must not run here") },
            )
        context.workspaceFile(CLUSTER_STATE).writeText(
            """{ "name": "future", "target": { "location": { "type": "mars", "sol": 42 } } }""",
        )
    }

    @Test
    fun `clean removes a workspace whose target type is not registered`() {
        assertThat(executor.executeTopLevel(Clean())).isZero()

        assertThat(context.workspaceFile(CLUSTER_STATE)).doesNotExist()
    }

    @Test
    fun `a command that reads the target fails before it runs`() {
        WorkspaceLocalStateFile(context.workingDirectory).bind(context.activeProfile.name)
        var ran = false
        val command =
            object : PicoBaseCommand() {
                override fun execute() {
                    ran = true
                }
            }

        assertThat(executor.executeTopLevel(command)).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(ran).isFalse()
        val output = (get<OutputHandler>() as BufferedOutputHandler).let { it.messages + it.errors.map { (message, _) -> message } }
        assertThat(output.joinToString("\n")).contains("this version does not know target type 'mars'. Known types: aws")
        assertThat(context.workspaceFile(CLUSTER_STATE)).exists()
    }

    @Test
    fun `a command in a workspace of another profile fails before it runs`() {
        context.workspaceFile(CLUSTER_STATE).writeText(
            """{ "name": "lab-cluster", "target": { "location": { "type": "aws", "region": "us-west-2" } } }""",
        )
        WorkspaceLocalStateFile(context.workingDirectory).bind("lab")
        var ran = false
        val command =
            object : PicoBaseCommand() {
                override fun execute() {
                    ran = true
                }
            }

        assertThat(executor.executeTopLevel(command)).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(ran).isFalse()
        val output = (get<OutputHandler>() as BufferedOutputHandler).let { it.messages + it.errors.map { (message, _) -> message } }
        assertThat(output.joinToString("\n")).contains("'lab'").contains("'default'")
    }

    /**
     * `init --clean` checks for live infrastructure with the active profile's account and region, so
     * under another profile it would look in the wrong place and could delete the only record of a
     * live cluster. It is refused, as every command that reads the target is.
     */
    @Test
    fun `init --clean in a workspace of another profile fails and keeps the state`() {
        val recorded = """{ "name": "lab-cluster", "target": { "location": { "type": "aws", "region": "us-west-2" } } }"""
        context.workspaceFile(CLUSTER_STATE).writeText(recorded)
        WorkspaceLocalStateFile(context.workingDirectory).bind("lab")

        assertThat(executor.executeTopLevel(Init().also { it.clean = true })).isEqualTo(Constants.ExitCodes.ERROR)

        val output = (get<OutputHandler>() as BufferedOutputHandler).let { it.messages + it.errors.map { (message, _) -> message } }
        assertThat(output.joinToString("\n")).contains("is bound to profile 'lab', but the profile asked for is 'default'")
        assertThat(context.workspaceFile(CLUSTER_STATE)).hasContent(recorded)
    }

    /**
     * `socks stop` stops a local process and reaches no account or region, so a workspace whose
     * location no longer matches the profile can still stop its tunnel, where any other command is
     * refused.
     *
     * Control: remove `@TargetLess` from [SocksStop]; the check refuses it, the exit code is an error
     * and the tunnel is never stopped.
     */
    @Test
    fun `socks stop runs in a workspace whose location no longer matches the profile`() {
        context.workspaceFile(CLUSTER_STATE).writeText(
            """{ "name": "c", "target": { "location": { "type": "aws", "region": "eu-west-1" } } }""",
        )
        whenever(socksProxyService.stop()).thenReturn(TunnelStopResult.NotRunning)
        var ran = false
        val command =
            object : PicoBaseCommand() {
                override fun execute() {
                    ran = true
                }
            }

        assertThat(executor.executeTopLevel(command)).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(ran).isFalse()

        assertThat(executor.executeTopLevel(SocksStop())).isZero()
        verify(socksProxyService).stop()
    }

    /**
     * A set-up profile whose file does not parse gives no location to compare, so a command that
     * needs the target fails at the check, naming the file, and never runs. `kit list` reads neither
     * the target nor the profile file, so it still runs.
     *
     * Control: make `WorkspaceTargetCheck.activeLocation` return null on a `ProfileFileException`
     * and skip the comparison; the command then runs and the exit code is zero.
     */
    @Test
    fun `a command in a workspace of another location fails at the check when the profile does not read`() {
        context.workspaceFile(CLUSTER_STATE).writeText(
            """{ "name": "c", "target": { "location": { "type": "aws", "region": "eu-west-1" } } }""",
        )
        WorkspaceLocalStateFile(context.workingDirectory).bind(context.activeProfile.name)
        val profileFile = File(context.profileDir, Constants.ConfigPaths.PROFILE_FILE)
        profileFile.writeText("destination: [")
        var ran = false
        val command =
            object : PicoBaseCommand() {
                override fun execute() {
                    ran = true
                }
            }

        assertThat(executor.executeTopLevel(command)).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(ran).isFalse()
        val output = (get<OutputHandler>() as BufferedOutputHandler).let { it.messages + it.errors.map { (message, _) -> message } }
        assertThat(output.joinToString("\n"))
            .contains("The active profile 'default' cannot be read")
            .contains(profileFile.absolutePath)

        assertThat(executor.executeTopLevel(KitList())).isZero()
    }
}
