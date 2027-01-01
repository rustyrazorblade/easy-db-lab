package com.rustyrazorblade.easydblab.commands.managed

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.FixtureTargetPlugin
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.aws.AwsTargetPlugin
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestinationAccess
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.fixtureEventSerializers
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.proxy.DefaultProxyAvailability
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.ManagedKubeconfig
import com.rustyrazorblade.easydblab.services.MintedKubeconfig
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider
import com.rustyrazorblade.easydblab.services.RequirementCheckDeps
import com.rustyrazorblade.easydblab.services.WorkspaceTargetCheck
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterAccess
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureManagedDestination
import com.rustyrazorblade.easydblab.services.lifecycle.FixtureRegionLocation
import com.rustyrazorblade.easydblab.services.lifecycle.fixtureLifecycleSerializers
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.plus
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * A test workspace whose active profile is on the fixture destination `managed`, and the real
 * command executor over it, so a managed command's test runs the whole lifecycle (workspace check,
 * module loading, proxy preflight, backup) with the target's ports replaced by fixtures.
 *
 * [AwsDestinationAccess] is bound to throw: no managed command may reach the AWS destination.
 */
object ManagedWorkspace {
    /** The message the AWS binding fails with. */
    const val AWS_REACHED = "the managed path reached the AWS destination"

    /** The managed fixture's region. */
    const val REGION = "fix-west-1"

    /** How many more nodes than asked for the fake sees `Ready`, so a test tells the measured count from the asked one. */
    const val EXTRA_READY_NODES = 1

    /** The access a fixture provisioning returns. */
    val ACCESS =
        ClusterAccess("https://cluster.example.invalid", "Y2E=", { "token" }, nodeCount = 3, allowedCidrs = listOf("192.0.2.10/32"))

    /**
     * The modules every managed test adds: the failure reporter, the throwing AWS destination, and
     * a kubeconfig mint that writes the workspace kubeconfig with no cluster.
     */
    fun modules(): List<Module> =
        listOf(
            module {
                single { CommandFailureReporter(get(), emptyList()) }
                single<AwsDestinationAccess> { AwsDestinationAccess { error(AWS_REACHED) } }
                single<ManagedKubeconfig> {
                    val workspace = get<Context>().workingDirectory
                    ManagedKubeconfig { access ->
                        val file = WorkspaceKubeconfig.file(workspace).apply { writeText("apiVersion: v1\n") }
                        MintedKubeconfig(file, access.nodeCount + EXTRA_READY_NODES)
                    }
                }
            },
        )

    /**
     * A plugin of [type] whose command module is [commands]. A second plugin in one registry passes
     * no [serializers]: the registry refuses two plugins that register the same serial name.
     */
    fun plugin(
        isVm: Boolean = false,
        type: String = FixtureManagedDestination.TYPE,
        serializers: SerializersModule = fixtureEventSerializers + fixtureLifecycleSerializers,
        commands: (Target?) -> Module,
    ): TargetPlugin =
        FixtureTargetPlugin(
            type,
            serializers,
            displayName = "Managed fixture",
            isVm = isVm,
            commands = commands,
        )

    /** Declares a registry of AWS and [plugins], and a saved profile on the `managed` destination. */
    fun declare(
        koin: Koin,
        plugins: List<TargetPlugin>,
    ) {
        val registry = TargetPlugins(listOf(AwsTargetPlugin()) + plugins)
        val environment = ProcessEnvironment(emptyMap())
        val store = ProfileStore(koin.get<Context>().profileDir, registry.serializers, SetupBridgeDoubles.NoEarlierProfile)
        store.replace(Profile(email = "user@example.com", destination = FixtureManagedDestination(FixtureRegionLocation(REGION))))
        koin.declare(registry)
        koin.declare(environment)
        koin.declare(PreviewDestinations(environment, registry, koin.get()))
        koin.declare(store)
        koin.declare<ProfileAccess>(ProfileAccess(store::load))
    }

    /** The real executor over the test workspace. */
    fun executor(koin: Koin): DefaultCommandExecutor {
        val context = koin.get<Context>()
        val manager = koin.get<ClusterStateManager>()
        val store = koin.get<ProfileStore>()
        return DefaultCommandExecutor(
            context = context,
            clusterStateManager = manager,
            requirementCheckDeps =
                RequirementCheckDeps(
                    profileStore = store,
                    dockerClientProvider = mock(),
                    workspaceTarget =
                        WorkspaceTargetCheck(
                            manager,
                            store,
                            koin.get(),
                            koin.get<EventBus>(),
                            koin.get(),
                            koin.get(),
                        ) { context.activeProfile },
                    savedProfiles = koin.get(),
                    binding = koin.get(),
                ),
            resourceManager = mock<ResourceManager>(),
            eventBus = koin.get(),
            proxyPreflight = ProxyPreflight(manager, koin.get(), koin.get(), context.workingDirectory),
            proxyAvailability = DefaultProxyAvailability(),
            profileSetupProvider = ProfileSetupCommandProvider { error("profile setup must not run here") },
        )
    }

    /** Everything the event bus showed: messages and errors, in one text. */
    fun shown(koin: Koin): String =
        (koin.get<OutputHandler>() as BufferedOutputHandler)
            .let { it.messages + it.errors.map { (message, _) -> message } }
            .joinToString("\n")

    /** What [block] printed to stdout, where read-only display commands write. */
    fun stdout(block: () -> Unit): String {
        val original = System.out
        val captured = ByteArrayOutputStream()
        System.setOut(PrintStream(captured, true, Charsets.UTF_8))
        try {
            block()
        } finally {
            System.setOut(original)
        }
        return captured.toString(Charsets.UTF_8)
    }
}
