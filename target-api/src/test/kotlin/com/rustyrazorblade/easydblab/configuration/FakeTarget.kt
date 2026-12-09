package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * A target that exists only in these tests, so the neutral module's tests of `state.json` name no
 * provider: its [Location], [Infrastructure] and [TargetInitConfig], each registered as `fake`.
 */
@Serializable
@SerialName(FAKE_TYPE)
data class FakeLocation(
    override val region: String? = null,
) : Location {
    override val displayName: String
        get() = listOfNotNull(FAKE_TYPE, region).joinToString(" ")
}

/** The fake target's infrastructure; see [FakeLocation]. */
@Serializable
@SerialName(FAKE_TYPE)
data class FakeInfrastructure(
    val network: String,
) : Infrastructure

/** The fake target's init settings; see [FakeLocation]. */
@Serializable
@SerialName(FAKE_TYPE)
data class FakeInitConfig(
    val image: String = "",
) : TargetInitConfig {
    override val kind: String
        get() = FAKE_TYPE
}

/** The `type` of every fake target class. */
const val FAKE_TYPE = "fake"

/** The fake target's registrations, as a target module ships its own. */
val fakeStateSerializers: SerializersModule =
    SerializersModule {
        polymorphic(Location::class) { subclass(FakeLocation::class) }
        polymorphic(Infrastructure::class) { subclass(FakeInfrastructure::class) }
        polymorphic(TargetInitConfig::class) { subclass(FakeInitConfig::class) }
    }

/** The format of a fake-target workspace, with a legacy read that leaves the file as it is. */
fun fakeStateFormat(legacyRead: LegacyStateRead = LegacyStateRead { it }): ClusterStateFormat =
    ClusterStateFormat(fakeStateSerializers, legacyRead)
