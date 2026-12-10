package com.rustyrazorblade.easydblab.configuration.profile

import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.output.SetupPrompts
import com.rustyrazorblade.easydblab.services.ExternalIpService
import com.rustyrazorblade.easydblab.setup.SetupBridge
import kotlinx.serialization.modules.SerializersModule
import org.koin.core.module.Module
import org.koin.dsl.module
import java.io.File

/**
 * A test root's bindings for every [SetupBridge.IMPORTS] type, none of which does I/O beyond [dir]:
 * a scripted prompter, an event bus, a profile store and a context under [dir], an empty process
 * environment and a fixed external address.
 */
object SetupBridgeDoubles {
    /** The documentation address the external-address double returns. */
    const val EXTERNAL_IP = "192.0.2.10"

    /** The module, with the profile store reading [serializers]. */
    fun module(
        dir: File,
        serializers: SerializersModule,
    ): Module =
        module {
            single<Prompter> { TestPrompter() }
            single { EventBus() }
            single { SetupPrompts(get(), get()) }
            single { ProfileStore(File(dir, "profile"), serializers, NoEarlierProfile) }
            single { Context(easyDbLabUserDirectory = File(dir, "user"), workingDirectory = File(dir, "workspace").absoluteFile) }
            single { ProcessEnvironment(emptyMap()) }
            single<ExternalIpService> {
                object : ExternalIpService {
                    override fun getExternalIpAddress(): String = EXTERNAL_IP
                }
            }
        }

    /** A reader for a profile with no earlier file format. */
    object NoEarlierProfile : LegacyProfileReader {
        override fun holdsCredentials(values: Map<String, String>): Boolean = false

        override fun migrate(values: Map<String, String>): Profile? = null

        override fun setupPaths(values: Map<String, String>): Map<String, String> = emptyMap()
    }
}
