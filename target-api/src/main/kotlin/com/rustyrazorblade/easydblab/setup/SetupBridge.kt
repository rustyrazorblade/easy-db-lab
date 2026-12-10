package com.rustyrazorblade.easydblab.setup

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.output.SetupPrompts
import com.rustyrazorblade.easydblab.services.ExternalIpService
import org.koin.core.Koin
import org.koin.core.KoinApplication
import org.koin.core.error.DefinitionOverrideException
import org.koin.core.module.Module
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.reflect.KClass

/**
 * One type that a destination's setup application takes from the main (root) Koin application, and
 * the binding that does it.
 *
 * Build one with [setupImport]. The binding is a `single` that returns the root's object, so the
 * setup application and the root share it, and closing the setup application does not close it.
 *
 * @property type the imported type, which a setup module must not bind itself
 * @property bind declares the binding in a module, given the root
 */
class SetupImport(
    val type: KClass<*>,
    val bind: Module.(root: Koin) -> Unit,
)

/** The [SetupImport] of [T]. The type is reified because Koin declares a binding only for a reified type. */
inline fun <reified T : Any> setupImport(): SetupImport = SetupImport(T::class) { root -> single<T> { root.get<T>() } }

/**
 * The root objects every destination's setup module may use: the one list of them.
 *
 * A setup module binds its own objects and takes these from the root through [setupBridge]. It must
 * not bind one of these types itself: [setupApplication] refuses a second binding.
 */
object SetupBridge {
    /** The imported types, in the order they are bound. */
    val IMPORTS: List<SetupImport> =
        listOf(
            setupImport<Prompter>(),
            setupImport<SetupPrompts>(),
            setupImport<ProfileStore>(),
            setupImport<EventBus>(),
            setupImport<Context>(),
            setupImport<ProcessEnvironment>(),
            setupImport<ExternalIpService>(),
        )
}

/** The module that binds every [SetupBridge.IMPORTS] type to [root]'s object. */
fun setupBridge(root: Koin): Module = module { SetupBridge.IMPORTS.forEach { it.bind(this, root) } }

/**
 * A new Koin application that holds [plugin]'s setup module and [setupBridge] over [root], and adds
 * nothing to [root]. The caller closes it.
 *
 * It runs with overrides off, so a setup module that binds a bridged type fails the build with
 * Koin's `DefinitionOverrideException`, which names the type. Koin saves a module's bindings one at
 * a time and throws on the first conflict, so building in [root] could leave half a module there;
 * building here leaves [root] as it was, and the half-built application is closed before the
 * exception leaves.
 */
fun setupApplication(
    plugin: TargetPlugin,
    root: Koin,
): KoinApplication =
    koinApplication { allowOverride(false) }.also { app ->
        try {
            app.modules(setupBridge(root), plugin.setupModule())
        } catch (e: DefinitionOverrideException) {
            app.close()
            throw e
        }
    }
