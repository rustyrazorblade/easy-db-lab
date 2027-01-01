package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.AwsTestModules
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.RedisConfiguration
import com.rustyrazorblade.easydblab.events.RedisEndpoint
import com.rustyrazorblade.easydblab.events.RedisPublisher
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.kernel.ProviderErrorHandler
import com.rustyrazorblade.easydblab.providers.aws.AwsErrorHandler
import com.rustyrazorblade.easydblab.providers.aws.awsClientsModule
import com.rustyrazorblade.easydblab.providers.docker.Docker
import com.rustyrazorblade.easydblab.providers.docker.DockerClientInterface
import com.rustyrazorblade.easydblab.providers.docker.DockerClientProvider
import com.rustyrazorblade.easydblab.providers.docker.DockerErrorHandler
import com.rustyrazorblade.easydblab.providers.docker.dockerModule
import com.rustyrazorblade.easydblab.providers.ssh.SSHConfiguration
import com.rustyrazorblade.easydblab.providers.ssh.SSHConnectionProvider
import com.rustyrazorblade.easydblab.services.ClusterBackupService
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.ProfileRestartRequest
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider
import com.rustyrazorblade.easydblab.services.RestoreBinding
import com.rustyrazorblade.easydblab.services.VpcRestoreService
import com.rustyrazorblade.easydblab.services.WorkspaceTargetCheck
import com.rustyrazorblade.easydblab.services.bringup.aws.Ec2BringUpPorts
import com.rustyrazorblade.easydblab.services.packer.PackerImage
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.Koin
import org.koin.core.annotation.KoinInternalApi
import org.koin.core.definition.BeanDefinition
import org.koin.core.parameter.ParametersHolder
import org.koin.core.parameter.parametersOf
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File
import java.time.Clock
import java.time.ZoneId
import kotlin.reflect.KClass

/**
 * Resolves every definition in every production Koin module the CLI starts with
 * ([KoinModules.getAllModules]), so a registration Koin cannot build fails here, not in a real `up`.
 *
 * The trap this guards: `singleOf`/`factoryOf` resolve every constructor parameter with `get()` and
 * ignore Kotlin default values, so a class with a defaulted `Int`, `Duration` or function parameter
 * registered that way throws `NoDefinitionFoundException` the first time it is resolved. Koin's own
 * `verify()` does not catch it: it treats a defaulted parameter as optional and passes. Only an
 * actual `get()` does.
 *
 * Only external clients and ports are replaced: the AWS SDK clients, the SSH connection pool (which
 * loads a key file), the Docker client, Redis, and the profile and workspace locations.
 * Everything else is the production wiring.
 */
class KoinModulesResolutionTest {
    @TempDir
    lateinit var tempDir: File

    /** What `Main` resolves before the graph: the test's workspace and user directory, and [profile]. */
    private fun ready(
        profile: ActiveProfile = ActiveProfile.BUILT_IN,
        environment: ProcessEnvironment = ProcessEnvironment(emptyMap()),
    ): StartupProfile.Ready {
        val user = File(tempDir, "home")
        // The production store binding reads this profile; only its directory is the test's.
        TestProfiles.storeWith(File(user, "profiles/${profile.name}"))
        return StartupProfile.Ready(File(tempDir, "workspace").apply { mkdirs() }, user, environment, profile)
    }

    /** The external clients and ports, replaced so resolution touches no network, key file or home directory. */
    private fun externalPortsModule() =
        module {
            single<RedisConfiguration> { RedisConfiguration.NotConfigured }
            // The publisher pings Redis on construction; a mock stands in with the endpoint it reports.
            single<RedisPublisher> { mock { on { endpoint } doReturn RedisEndpoint.parse("redis://localhost:6379/events") } }
            single<SSHConnectionProvider> { mock() }
            // Stubbed with `whenever`, not the `mock { on { } doReturn mock() }` DSL: detekt 1.23.8
            // crashes (an NPE in IgnoredReturnValue) resolving that nested form in this file.
            single<DockerClientProvider> {
                mock<DockerClientProvider>().also { whenever(it.getDockerClient()).thenReturn(mock<DockerClientInterface>()) }
            }
        } + AwsTestModules.mockedSdkClientsModule()

    /**
     * The runtime parameters each parameterized definition is resolved with, as its callers pass them.
     * A new parameterized definition needs an entry here; without one the test names it.
     */
    private fun parametersFor(
        type: KClass<*>,
        koin: Koin,
    ): ParametersHolder? =
        when (type) {
            Docker::class -> parametersOf(koin.get<Context>())
            PackerImage::class -> parametersOf(koin.get<Docker> { parametersOf(koin.get<Context>()) })
            else -> null
        }

    @OptIn(KoinInternalApi::class)
    private fun productionDefinitions(): List<BeanDefinition<*>> =
        KoinModules
            .getAllModules(ready())
            .flatMap { module -> module.mappings.values }
            .map { factory -> factory.beanDefinition }
            .distinct()

    @Test
    fun `every definition in the production modules resolves`() {
        val definitions = productionDefinitions()
        val app = koinApplication { modules(KoinModules.getAllModules(ready()) + externalPortsModule()) }
        try {
            val koin = app.koin
            val failures =
                definitions.mapNotNull { definition ->
                    val type = definition.primaryType
                    val parameters = parametersFor(type, koin)
                    runCatching {
                        koin.get<Any>(type, definition.qualifier) { parameters ?: parametersOf() }
                    }.exceptionOrNull()?.let { error -> describe(definition, error) }
                }

            assertThat(definitions).isNotEmpty
            assertThat(failures).isEmpty()
        } finally {
            app.close()
        }
    }

    /**
     * `up` asks Koin for [Ec2BringUpPorts], and [bringUpModule] is the only binding. Resolving it from
     * the production list fails with a missing definition if `bringUpModule` is dropped from
     * [KoinModules], and with the missing dependency if one of its `get<>()` calls breaks; the test
     * above resolves only what is registered, so it cannot see a dropped module.
     */
    @Test
    fun `the production modules bind the EC2 bring-up ports to the EC2 and K3s composition`() {
        val app = koinApplication { modules(KoinModules.getAllModules(ready()) + externalPortsModule()) }
        try {
            assertThat(app.koin.get<Ec2BringUpPorts>()).isInstanceOf(Ec2K3sBringUp::class.java)
        } finally {
            app.close()
        }
    }

    /**
     * The executor is resolved at startup, before profile setup may have written a `profile.yaml`, so
     * the backup and VPC restore services, which build S3 and EC2 clients, stay unbuilt until a
     * command needs them. The target registry is not checked: the profile store needs it at startup.
     *
     * Control: take `ClusterBackupService` eagerly in `IncrementalBackupHook`, or `VpcRestoreService`
     * in `EnvVpcRestore`; resolving the executor then throws.
     */
    @Test
    fun `resolving the executor builds no ClusterBackupService or VpcRestoreService`() {
        val refusing =
            module {
                single<ClusterBackupService> { error("the backup service was built") }
                single<VpcRestoreService> { error("the VPC restore service was built") }
            }
        val app =
            koinApplication {
                allowOverride(true)
                modules(KoinModules.getAllModules(ready()) + externalPortsModule() + refusing)
            }
        try {
            assertThat(app.koin.get<CommandExecutor>()).isInstanceOf(DefaultCommandExecutor::class.java)
        } finally {
            app.close()
        }
    }

    /** The read commands inject the wall clock and the zone their time options resolve against. */
    @Test
    fun `the production modules bind the system clock and the system zone`() {
        val app = koinApplication { modules(KoinModules.getAllModules(ready()) + externalPortsModule()) }
        try {
            assertThat(app.koin.get<Clock>()).isEqualTo(Clock.systemUTC())
            assertThat(app.koin.get<ZoneId>()).isEqualTo(ZoneId.systemDefault())
        } finally {
            app.close()
        }
    }

    /**
     * The reporter collects its handlers with `getAll()` only when a command fails, so a handler
     * whose module is dropped from the list would show a raw error instead of its remedy.
     */
    @Test
    fun `the production modules register the AWS and Docker error handlers`() {
        val app = koinApplication { modules(KoinModules.getAllModules(ready()) + externalPortsModule()) }
        try {
            assertThat(app.koin.getAll<ProviderErrorHandler>())
                .hasAtLeastOneElementOfType(AwsErrorHandler::class.java)
                .hasAtLeastOneElementOfType(DockerErrorHandler::class.java)
        } finally {
            app.close()
        }
    }

    /**
     * The graph is built over the profile `Main` resolved: the context, its directories and the
     * preview gate all use the one [StartupProfile.Ready].
     *
     * Control: bind `ActiveProfile.BUILT_IN` in `contextModule`; the profile is then `default`.
     */
    @Test
    fun `the graph from getAllModules holds the ready profile and environment`() {
        val environment = ProcessEnvironment(mapOf("EASY_DB_LAB_PROFILE" to "lab"))
        val ready = ready(ActiveProfile("lab", ProfileSource.ENVIRONMENT), environment)
        val app = koinApplication { modules(KoinModules.getAllModules(ready) + externalPortsModule()) }
        try {
            val context = app.koin.get<Context>()
            assertThat(context.profile).isEqualTo("lab")
            assertThat(context.activeProfile.source).isEqualTo(ProfileSource.ENVIRONMENT)
            assertThat(app.koin.get<ActiveProfile>()).isEqualTo(ready.profile)
            assertThat(context.profileDir).isEqualTo(File(ready.userDirectory, "profiles/lab"))
            assertThat(context.workingDirectory).isEqualTo(ready.startDirectory)
            assertThat(app.koin.get<ProcessEnvironment>()).isSameAs(environment)
        } finally {
            app.close()
        }
    }

    /**
     * The second run of `profile setup --name lab` builds the graph over `(lab, COMMAND_OPTION)`: the
     * store and the SSH key are the named profile's, the setup command resolves in it, and the graph
     * holds one restart request, which the command writes and `CliRun` reads.
     *
     * Controls: bind the `ProfileStore` over `profiles/default` (the store and key rows fail); bind
     * `ProfileRestartRequest` as a factory (the request row fails).
     */
    @Test
    fun `the graph of the second run is built over the profile --name named`() {
        val lab = ActiveProfile("lab", ProfileSource.COMMAND_OPTION)
        val ready = ready().copy(profile = lab)
        val app = koinApplication { modules(KoinModules.getAllModules(ready) + externalPortsModule()) }
        try {
            val labDir = File(ready.userDirectory, "profiles/lab")
            assertThat(app.koin.get<Context>().activeProfile).isEqualTo(lab)
            assertThat(app.koin.get<ProfileStore>().profileDir).isEqualTo(labDir)
            assertThat(File(app.koin.get<SSHConfiguration>().keyPath).parentFile).isEqualTo(labDir.absoluteFile)
            // The command records the request and `CliRun` reads it, so both must get one instance.
            assertThat(app.koin.get<ProfileRestartRequest>()).isSameAs(app.koin.get<ProfileRestartRequest>())
            assertThat(app.koin.getOrNull<ProfileSetupCommandProvider>()).isNotNull
        } finally {
            app.close()
        }
    }

    /**
     * The restore and the workspace check take the ready profile from the graph, so a restore records
     * it and the check compares against it.
     *
     * Control: bind `ActiveProfile.BUILT_IN` in either binding; the restore's profile is then `default`,
     * or the check's refusal names `default` as the profile asked for.
     */
    @Test
    fun `the restore and the workspace check use the ready profile`() {
        val ready = ready(ActiveProfile("lab", ProfileSource.ENVIRONMENT))
        val app = koinApplication { modules(KoinModules.getAllModules(ready) + externalPortsModule()) }
        try {
            val restore = app.koin.get<RestoreBinding>()
            assertThat(ActiveProfile(restore.name, restore.source)).isEqualTo(ready.profile)
            app.koin.get<ClusterStateManager>().replace(ClusterState(name = "c", target = TestProfiles.awsTarget()))
            WorkspaceLocalStateFile(ready.startDirectory).bind("other")

            assertThatThrownBy { app.koin.get<WorkspaceTargetCheck>().verify() }
                .isInstanceOf(CommandFailedException::class.java)
                .hasMessageContaining("is bound to profile 'other', but the profile asked for is 'lab' (from EASY_DB_LAB_PROFILE)")
        } finally {
            app.close()
        }
    }

    /** The reporter builds before any profile exists, so both handlers must resolve without one. */
    @Test
    fun `the AWS and Docker error handlers resolve with no user profile bound`() {
        val app = koinApplication { modules(awsClientsModule, dockerModule) }
        try {
            assertThat(app.koin.getAll<ProviderErrorHandler>())
                .hasAtLeastOneElementOfType(AwsErrorHandler::class.java)
                .hasAtLeastOneElementOfType(DockerErrorHandler::class.java)
        } finally {
            app.close()
        }
    }

    private fun describe(
        definition: BeanDefinition<*>,
        error: Throwable,
    ): String {
        val root = generateSequence(error) { it.cause }.last()
        val name = definition.qualifier?.let { "${definition.primaryType.qualifiedName} ($it)" } ?: definition.primaryType.qualifiedName
        return "$name: ${root::class.simpleName}: ${root.message}"
    }
}
