package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.events.fixtureEventSerializers
import kotlinx.serialization.modules.SerializersModule
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * A stand-in [TargetPlugin] that registers [com.rustyrazorblade.easydblab.events.FixtureProviderEvent],
 * so a test can build a [TargetPlugins] registry with a target's own event and no real target.
 *
 * A test states [isVm], as every target does, and sets the other values and the setup module it needs: a preview with [complete] false, a
 * destination whose `init` is not built with [initAvailable] false, or a setup module that binds a
 * flow.
 */
open class FixtureTargetPlugin(
    override val type: String = TYPE,
    override val serializers: SerializersModule = fixtureEventSerializers,
    override val displayName: String = "Fixture",
    override val complete: Boolean = true,
    override val initAvailable: Boolean = true,
    override val isVm: Boolean,
    private val setup: () -> Module = { module {} },
) : TargetPlugin {
    /** The no-argument form the service loader needs; the fixture states its VM answer here. */
    constructor() : this(isVm = true)

    override fun setupModule(): Module = setup()

    companion object {
        /** The fixture's default type. */
        const val TYPE = "fix"
    }
}
