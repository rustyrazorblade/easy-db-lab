package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import org.koin.core.Koin
import org.koin.core.error.DefinitionOverrideException
import org.koin.core.module.Module

/**
 * Loads the command module of the active profile's target into the Koin graph, so a managed
 * target's lifecycle ports are bound before `init`, `up`, `down` or `status` resolve them. A REPL or
 * server session loads it once, and builds it again only when a command that reads the target
 * finds a different recorded target, as after an `init` or `down` in the same session.
 *
 * Overrides are off: a plugin adds bindings and never replaces one the core binds. A module that
 * binds a type the core already provides fails the command with [Event.Command.PluginModuleConflict],
 * naming the type, before anything runs.
 *
 * @param plugins the registered targets
 * @param profileStore the active profile, whose destination names the target
 * @param clusterStateManager the workspace's state, whose target the module is built for
 * @param eventBus where the conflict is reported
 */
class PluginModuleLoader(
    private val plugins: TargetPlugins,
    private val profileStore: ProfileStore,
    private val clusterStateManager: ClusterStateManager,
    private val eventBus: EventBus,
) {
    /**
     * Loads the module into [koin] unless an earlier command loaded it for the same recorded target.
     * A target-less command keeps whatever module is loaded.
     *
     * @param readsTarget false for a target-less command, which never decodes the workspace's target
     * @throws CommandFailedException when the module binds a type the core already provides
     */
    fun load(
        koin: Koin,
        readsTarget: Boolean,
    ) {
        val loaded = koin.getOrNull<LoadedTargetModule>()
        val target = recordedTarget(readsTarget)
        if (loaded != null && (!readsTarget || loaded.target == target)) return
        loaded?.let { koin.unloadModules(listOf(it.module)) }
        val plugin = plugins.forType(profileStore.load().destination.kind)
        val module = plugin.module(target)
        try {
            koin.loadModules(listOf(module), allowOverride = false)
        } catch (e: DefinitionOverrideException) {
            val conflict = Event.Command.PluginModuleConflict(plugin.displayName, e.message.orEmpty())
            eventBus.emit(conflict)
            throw CommandFailedException(conflict.toDisplayString(), e)
        }
        koin.declare(LoadedTargetModule(plugin.type, target, module), allowOverride = true)
    }

    private fun recordedTarget(readsTarget: Boolean): Target? =
        if (readsTarget && clusterStateManager.exists()) clusterStateManager.load().target else null
}

/**
 * The mark that a graph holds the command module of the target [type], built for [target], so a REPL
 * or server session that runs many commands loads it once per recorded target.
 *
 * @property type the target whose module is loaded
 * @property target the recorded target the module was built for, null before `init`
 * @property module the loaded module, unloaded when the recorded target changes
 */
data class LoadedTargetModule(
    val type: String,
    val target: Target?,
    val module: Module,
)
