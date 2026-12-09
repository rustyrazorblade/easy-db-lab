package com.rustyrazorblade.easydblab.events

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * An [Event.Provider] of a stand-in target, so the neutral module's tests and root's Redis tests
 * can send a target's own event without naming a real target.
 */
@Serializable
@SerialName(FixtureProviderEvent.SERIAL_NAME)
data class FixtureProviderEvent(
    val host: String,
    val attempt: Int = 1,
) : Event.Provider {
    override fun toDisplayString(): String = "Fixture check on $host, attempt $attempt"

    companion object {
        /** The `type` of the event on the wire. */
        const val SERIAL_NAME = "Fixture.Checked"
    }
}

/** The stand-in target's event registration, as a target's plugin ships its own. */
val fixtureEventSerializers: SerializersModule =
    SerializersModule {
        polymorphic(Event::class) { subclass(FixtureProviderEvent::class) }
    }
