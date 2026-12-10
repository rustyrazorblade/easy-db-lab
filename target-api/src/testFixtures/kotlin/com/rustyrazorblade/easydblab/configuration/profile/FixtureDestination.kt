package com.rustyrazorblade.easydblab.configuration.profile

import com.rustyrazorblade.easydblab.configuration.Location
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * A stand-in [Destination] of type `fix`, so a test can save and read a profile of a destination
 * that is not a real target.
 */
@Serializable
@SerialName(FixtureDestination.TYPE)
data class FixtureDestination(
    override val location: FixtureLocation,
    val endpoint: String = "",
) : Destination {
    override val kind: String
        get() = TYPE

    override val displayName: String
        get() = "Fixture"

    override val shown: List<ShownSetting>
        get() = listOf(ShownSetting("place", location.place), ShownSetting("endpoint", endpoint))

    companion object {
        /** The destination's `type`, the default type of `FixtureTargetPlugin`. */
        const val TYPE = "fix"
    }
}

/** The stand-in destination's location: one named place, with no region. */
@Serializable
@SerialName(FixtureDestination.TYPE)
data class FixtureLocation(
    val place: String,
) : Location {
    override val region: String?
        get() = null

    override val displayName: String
        get() = "${FixtureDestination.TYPE} $place"
}

/** The stand-in destination's registrations, for a profile store or a registry. */
val fixtureDestinationSerializers: SerializersModule =
    SerializersModule {
        polymorphic(Destination::class) { subclass(FixtureDestination::class) }
        polymorphic(Location::class) { subclass(FixtureLocation::class) }
    }
