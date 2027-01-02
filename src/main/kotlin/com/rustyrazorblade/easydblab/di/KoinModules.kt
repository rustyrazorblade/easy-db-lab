package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.kubernetes.kubernetesModule
import com.rustyrazorblade.easydblab.providers.aws.awsClientsModule
import com.rustyrazorblade.easydblab.providers.docker.dockerModule
import com.rustyrazorblade.easydblab.providers.ssh.sshModule
import com.rustyrazorblade.easydblab.proxy.proxyModule
import com.rustyrazorblade.easydblab.server.serverModule
import com.rustyrazorblade.easydblab.services.aws.awsServicesModule
import com.rustyrazorblade.easydblab.services.command.commandLifecycleModule
import com.rustyrazorblade.easydblab.services.kit.kitPhaseModule
import com.rustyrazorblade.easydblab.services.metrics.metricsStreamModule
import com.rustyrazorblade.easydblab.services.servicesModule
import org.koin.core.module.Module

/**
 * Central registry of all Koin modules for the application. Add new modules here as they are
 * created.
 */
object KoinModules {
    /**
     * Get all application modules for Koin initialization, over the workspace, user directory and
     * profile that [ready] carries.
     */
    fun getAllModules(ready: StartupProfile.Ready): List<Module> =
        listOf(
            contextModule(ready),
            outputModule,
            eventBusModule,
            dockerModule,
            sshModule,
            proxyModule,
            kubernetesModule,
            awsClientsModule,
            awsServicesModule,
            servicesModule,
            commandLifecycleModule,
            bringUpModule,
            serverModule,
            metricsStreamModule,
            configurationModule,
            commandsModule,
            kitPhaseModule,
            databaseLifecycleModule,
            prompterModule,
            awsSetupFlowModule,
        )
}
