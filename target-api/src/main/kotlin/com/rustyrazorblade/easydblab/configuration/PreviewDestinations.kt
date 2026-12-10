package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException

/**
 * The preview gate: which destinations a user may pick for a new profile and run `init` on.
 *
 * Every complete plugin is enabled. An incomplete one, a preview, is enabled only when
 * [Constants.Environment.PREVIEW_DESTINATIONS] names its type, or holds `all`. Entries are trimmed,
 * an empty entry is ignored, and a type matches exactly, case included. No code here names a
 * destination type.
 *
 * A gate entry that names no plugin's type fails the read: [Event.Setup.UnknownPreviewDestination],
 * then a [CommandFailedException] with the same text. The gate is read only where it is consulted:
 * [enabled] (the new-profile picker's list) and [isEnabled] for a preview.
 *
 * Only a new-profile `profile setup` and `init` read the gate. A saved profile's review and every
 * command after `init` never do, so a profile set up under the gate keeps working when it is unset.
 */
class PreviewDestinations(
    private val environment: ProcessEnvironment,
    private val plugins: TargetPlugins,
    private val eventBus: EventBus,
) {
    /**
     * The enabled plugins, in the registry's order: every complete one and every one the gate names.
     *
     * @throws CommandFailedException after [Event.Setup.UnknownPreviewDestination] when the gate
     *   names a type no plugin has
     */
    fun enabled(): List<TargetPlugin> {
        val named = named()
        return plugins.all.filter { it.complete || named.includes(it.type) }
    }

    /**
     * Whether [plugin] is enabled. A complete plugin is, and the gate is not read for it, so an
     * unknown entry never fails it. A preview is enabled when [enabled] holds it.
     *
     * @throws CommandFailedException as [enabled] does, for a preview only
     */
    fun isEnabled(plugin: TargetPlugin): Boolean = plugin.complete || enabled().any { it.type == plugin.type }

    private fun named(): Named {
        val entries =
            environment[Constants.Environment.PREVIEW_DESTINATIONS]
                .orEmpty()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        val unknown = entries.filterNot { it == Constants.Environment.PREVIEW_DESTINATIONS_ALL || it in plugins.types }.distinct()
        if (unknown.isNotEmpty()) {
            val event = Event.Setup.UnknownPreviewDestination(Constants.Environment.PREVIEW_DESTINATIONS, unknown, plugins.types.toList())
            eventBus.emit(event)
            throw CommandFailedException(event.toDisplayString())
        }
        return Named(all = Constants.Environment.PREVIEW_DESTINATIONS_ALL in entries, types = entries.toSet())
    }

    /** What the gate names: every type, or the listed ones. */
    private data class Named(
        val all: Boolean,
        val types: Set<String>,
    ) {
        fun includes(type: String): Boolean = all || type in types
    }
}
