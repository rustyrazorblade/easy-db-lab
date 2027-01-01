package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.services.ClusterBackupService
import com.rustyrazorblade.easydblab.services.PluginModuleLoader
import org.koin.dsl.module

/**
 * The command gates and the post-success hooks the command executor runs.
 *
 * The gate order is the one list below. [CommandGates] and [PostSuccessHooks] are `factory`
 * definitions, so each resolve builds them over the bindings in the graph at that moment; a test
 * declares its own inputs and then resolves them. Production resolves each once, in the executor
 * single. [ProcessExit] is bound in `servicesModule`, not here, so a test graph keeps its throwing
 * one.
 *
 * Each `Lazy` keeps a dependency chain off the startup path: profile setup runs with no
 * `profile.yaml`, so the target registry and the S3 backup service are built only when first used.
 */
val commandLifecycleModule =
    module {
        factory {
            val koin = getKoin()
            CommandGates(
                listOf(
                    WorkspaceTargetGate(get()),
                    WorkspaceBindGate(get(), get()),
                    ProfileSetupGate(get(), get(), get(), get(), get(), get()),
                    TargetModulesGate(
                        lazy { PluginModuleLoader(koin.get<TargetPlugins>(), koin.get(), koin.get(), koin.get()) },
                        koin,
                    ),
                    DockerGate(get(), get(), get()),
                    SshKeyGate(get(), get(), get()),
                    ProxyGate(get()),
                ),
            )
        }

        factory {
            val koin = getKoin()
            PostSuccessHooks(
                listOf(
                    IncrementalBackupHook(get(), lazy { koin.get<ClusterBackupService>() }, get<Context>().workingDirectory, get()),
                ),
            )
        }
    }
