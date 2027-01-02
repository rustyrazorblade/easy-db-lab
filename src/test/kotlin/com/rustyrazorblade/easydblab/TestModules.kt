package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.Version
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.di.awsSetupFlowModule
import com.rustyrazorblade.easydblab.di.commandsModule
import com.rustyrazorblade.easydblab.di.configurationModule
import com.rustyrazorblade.easydblab.di.databaseLifecycleModule
import com.rustyrazorblade.easydblab.di.prompterModule
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.providers.ssh.DefaultSSHConfiguration
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.providers.ssh.SSHConfiguration
import com.rustyrazorblade.easydblab.providers.ssh.SSHConnectionProvider
import com.rustyrazorblade.easydblab.proxy.EnvScriptWriter
import com.rustyrazorblade.easydblab.proxy.ProcessSocksProxyService
import com.rustyrazorblade.easydblab.proxy.ProxyEnvFile
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import com.rustyrazorblade.easydblab.proxy.SshProcessLauncher
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.proxy.WorkspaceShellTools
import com.rustyrazorblade.easydblab.services.CassandraBuildCatalog
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.ExternalIpService
import com.rustyrazorblade.easydblab.services.K8sReadOperations
import com.rustyrazorblade.easydblab.services.KitEndpointHost
import com.rustyrazorblade.easydblab.services.ProfileRestartRequest
import com.rustyrazorblade.easydblab.services.TailnetCleanup
import com.rustyrazorblade.easydblab.services.TailscaleService
import com.rustyrazorblade.easydblab.services.TeardownPlanner
import com.rustyrazorblade.easydblab.services.WorkspaceBinding
import com.rustyrazorblade.easydblab.services.command.ExitCalled
import com.rustyrazorblade.easydblab.services.command.ProcessExit
import com.rustyrazorblade.easydblab.services.command.commandLifecycleModule
import com.rustyrazorblade.easydblab.services.kit.kitPhaseModule
import com.rustyrazorblade.easydblab.ssh.ISSHClient
import com.rustyrazorblade.easydblab.ssh.MockSSHClient
import com.rustyrazorblade.easydblab.ssh.Response
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import java.io.File
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Test modules for Koin dependency injection in tests. */
object TestModules {
    /**
     * Core test modules that should always be loaded in tests. These modules provide mocks for
     * services that should NEVER make real calls during testing.
     *
     * Includes:
     * - AWS services (to prevent real API calls and charges)
     * - Output handlers (to capture output for testing)
     * - SSH services (to prevent real SSH connections)
     *
     * @param tempDir JUnit @TempDir directory for test isolation
     * @return List of core modules that should always be present in tests
     */
    fun coreTestModules(tempDir: File): List<Module> =
        listOf(
            AwsTestModules.contextModule(tempDir),
            testWorkspaceModule(),
            AwsTestModules.awsModule(),
            testTeardownModule(),
            testOutputModule(),
            testEventBusModule(),
            testSSHModule(),
            testCommandExecutorModule(),
            // The production gates and hooks, for a test that builds the real executor
            // (services.command.lifecycleExecutor). The exit they call throws ExitCalled instead of
            // ending the test JVM.
            commandLifecycleModule,
            module { single { ProcessExit { throw ExitCalled(it) } } },
            // The production binding: the real ClusterStateManager over the test Context's workspace.
            configurationModule,
            commandsModule,
            kitPhaseModule,
            databaseLifecycleModule,
            prompterModule,
            awsSetupFlowModule,
            // The real wall clock; a logs or tracing command test loads fixedTimeModule over it.
            module {
                single<Clock> { Clock.systemUTC() }
                single<ZoneId> { ZoneId.systemDefault() }
            },
            // Real: it only records a restart request.
            module { single { ProfileRestartRequest() } },
            // No preview destination is named, whatever the shell that runs the tests sets.
            module {
                single { ProcessEnvironment(emptyMap()) }
                single { PreviewDestinations(get(), get(), get()) }
            },
        )

    /**
     * The root bindings over the test workspace that [AwsTestModules.contextModule] creates: the kit
     * endpoint host, the tool wrappers, the env script and the SOCKS proxy state.
     */
    fun testWorkspaceModule(): Module =
        module {
            // The production binding: it asks for K8sReadOperations only to resolve an endpoint
            // served by one pod, so a test of a NodePort-only kit needs no cluster binding.
            single { KitEndpointHost.of { get<K8sReadOperations>() } }

            // Real: it only writes and removes the packaged tool wrappers in a workspace's bin/.
            single { ToolWrapperInstaller() }

            // Real: the wrappers, then the network mode, in the test workspace.
            single { EnvScriptWriter(DirectSshRoute(22)) }
            single { WorkspaceShellTools(get(), get()) }

            // Real: the workspace binding over the test workspace's state.local.json and state.json.
            single { WorkspaceBinding(get(), get(), get(), get()) }

            // Real, over the test workspace, so stopping a tunnel (`down`, `socks stop`) runs the
            // real state file and env file code. Its ssh launcher refuses to start anything: a test
            // that needs a tunnel to start registers its own service with a fake launcher.
            single { ProxyEnvFile(get<Context>().workingDirectory) }
            single<SocksProxyService> {
                ProcessSocksProxyService(
                    get(),
                    { _, _, _ -> false },
                    get(),
                    processLauncher = SshProcessLauncher { _, _ -> error("tests never launch ssh") },
                    envFile = get(),
                )
            }
        }

    /** A fixed `Clock` (2026-12-19T18:00:00Z) and the `America/Los_Angeles` zone, for the logs and tracing command tests. */
    fun fixedTimeModule(): Module =
        module {
            single<Clock> { FIXED_CLOCK }
            single<ZoneId> { FIXED_ZONE }
        }

    /** The instant [fixedTimeModule] freezes the clock at. */
    val FIXED_CLOCK: Clock = Clock.fixed(Instant.parse("2026-12-19T18:00:00Z"), ZoneOffset.UTC)

    /** The zone [fixedTimeModule] binds. */
    val FIXED_ZONE: ZoneId = ZoneId.of("America/Los_Angeles")

    /** Captured output and node lines; see [NeutralTestModules.outputModule]. */
    fun testOutputModule() = NeutralTestModules.outputModule()

    /**
     * The root bindings next to the AWS ones: the jobs `down` delegates to, built when the command
     * first asks for one so a test can still swap the Tailscale service or the user before then, the
     * published Cassandra builds, and a fixed external IP.
     */
    fun testTeardownModule() =
        module {
            single<TailscaleService> { mock() }
            factory { TailnetCleanup(get(), get(), get()) }
            factory { TeardownPlanner(get()) }

            // Published Cassandra builds. Mocked rather than real: resolving it for real would
            // create the account bucket. Its defaults (no builds, no match) are what a profile
            // that has never run `cassandra build` actually looks like.
            single { mock<CassandraBuildCatalog>() }

            // Fake external IP resolver so tests never make a network call
            single<ExternalIpService> {
                object : ExternalIpService {
                    override fun getExternalIpAddress(): String = "203.0.113.10"
                }
            }
        }

    /** An event bus that writes into the captured output; see [NeutralTestModules.eventBusModule]. */
    fun testEventBusModule() = NeutralTestModules.eventBusModule()

    /**
     * Creates a test CommandExecutor module with a simple pass-through implementation.
     * This directly calls command.call() without the full lifecycle to keep tests simple.
     */
    fun testCommandExecutorModule() =
        module {
            single<CommandExecutor> {
                object : CommandExecutor {
                    override fun <T : PicoCommand> execute(commandFactory: () -> T): Int {
                        val command = commandFactory()
                        return command.call()
                    }

                    override fun <T : PicoCommand> schedule(commandFactory: () -> T) {
                        // For tests, just execute immediately
                        val command = commandFactory()
                        command.call()
                    }
                }
            }
        }

    /** Creates a test SSH module with mock implementations. */
    fun testSSHModule() =
        module {
            // Mock SSH configuration
            single<SSHConfiguration> { DefaultSSHConfiguration(keyPath = "test") }

            // Mock SSH connection provider
            single<SSHConnectionProvider> {
                object : SSHConnectionProvider {
                    private val mockClient = MockSSHClient()

                    override fun discard(host: Host) = Unit

                    override fun getConnection(host: Host): ISSHClient = mockClient

                    override fun stop() {
                        // No-op for mock implementation
                    }
                }
            }

            // Mock remote operations service
            factory<RemoteOperationsService> {
                object : RemoteOperationsService {
                    override fun executeRemotely(
                        host: Host,
                        command: String,
                        output: Boolean,
                        secret: Boolean,
                    ): Response = Response("")

                    override fun executeRemotelyWithInput(
                        host: Host,
                        command: String,
                        input: String,
                        output: Boolean,
                    ): Response = Response("")

                    override fun upload(
                        host: Host,
                        local: Path,
                        remote: String,
                        notice: String,
                    ) {
                        // No-op for mock implementation
                    }

                    override fun uploadDirectory(
                        host: Host,
                        localDir: File,
                        remoteDir: String,
                    ) {
                        // No-op for mock implementation
                    }

                    override fun replaceDirectory(
                        host: Host,
                        localDir: File,
                        remoteDir: String,
                        owner: String,
                    ) {
                        // No-op for mock implementation
                    }

                    override fun download(
                        host: Host,
                        remote: String,
                        local: Path,
                    ) {
                        // No-op for mock implementation
                    }

                    override fun downloadDirectory(
                        host: Host,
                        remoteDir: String,
                        localDir: File,
                        includeFilters: List<String>,
                        excludeFilters: List<String>,
                    ) {
                        // No-op for mock implementation
                    }

                    override fun getRemoteVersion(
                        host: Host,
                        inputVersion: String,
                    ): Version =
                        if (inputVersion == "current") {
                            Version("/usr/local/cassandra/5.0")
                        } else {
                            Version.fromString(inputVersion)
                        }
                }
            }
        }

    /**
     * Creates a test Prompter module with a TestPrompter that returns predefined responses.
     * Use this when testing commands that require specific user input responses.
     *
     * @param responses Map of question text (or partial match) to response value
     * @return Module providing a TestPrompter with the given responses
     */
    fun testPrompterModule(responses: Map<String, String> = emptyMap()) =
        module {
            single<Prompter> { TestPrompter(responses) }
        }
}
