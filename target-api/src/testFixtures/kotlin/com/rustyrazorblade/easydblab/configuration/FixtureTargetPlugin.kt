package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.events.fixtureEventSerializers
import kotlinx.serialization.modules.SerializersModule
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * A stand-in [TargetPlugin] that registers [com.rustyrazorblade.easydblab.events.FixtureProviderEvent],
 * so a test can build a [TargetPlugins] registry with a target's own event and no real target.
 */
open class FixtureTargetPlugin(
    override val type: String = TYPE,
    override val serializers: SerializersModule = fixtureEventSerializers,
) : TargetPlugin {
    override val displayName: String = "Fixture"

    override val complete: Boolean = true

    override val initAvailable: Boolean = true

    override fun setupModule(): Module = module {}

    companion object {
        /** The fixture's default type. */
        const val TYPE = "fix"
    }
}
