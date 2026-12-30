package com.rustyrazorblade.easydblab.configuration.setuprules

import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import org.koin.core.component.KoinComponent
import org.koin.core.module.Module
import org.koin.dsl.module

/** A plain class a setup module may build. */
class PlainCheck

/** A class a setup module must not build: it resolves from the global root. */
class GlobalCheck : KoinComponent

/** The module a plugin takes from another file, which the first rule cannot see into. */
val elsewhereModule: Module = module { single { GlobalCheck() } }

/** The shared values of the rule fixtures; only [setupModule] differs. */
abstract class RulePlugin : TargetPlugin {
    override val type: String = "rule"
    override val displayName: String = "Rule"
    override val complete: Boolean = true
    override val initAvailable: Boolean = true
    override val isVm: Boolean = true
    override val serializers: SerializersModule = EmptySerializersModule()
}

/** Builds its own module of a plain class: both rules pass. */
class PlainPlugin : RulePlugin() {
    override fun setupModule(): Module = module { single { PlainCheck() } }
}

/** Builds a [KoinComponent] in a lambda of its own module: the first rule names it. */
class GlobalPlugin : RulePlugin() {
    override fun setupModule(): Module = module { factory { GlobalCheck() } }
}

/** Builds a [KoinComponent] by constructor reference: the first rule names it. */
class ReferencePlugin : RulePlugin() {
    override fun setupModule(): Module = module { single(createdAtStart = false) { make(::GlobalCheck) } }

    private fun make(build: () -> GlobalCheck): GlobalCheck = build()
}

/** Returns a module built in another file: the second rule fails. */
class ElsewherePlugin : RulePlugin() {
    override fun setupModule(): Module = elsewhereModule
}
