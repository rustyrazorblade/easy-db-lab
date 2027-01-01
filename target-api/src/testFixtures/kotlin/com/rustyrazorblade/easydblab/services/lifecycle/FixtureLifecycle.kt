package com.rustyrazorblade.easydblab.services.lifecycle

import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.Infrastructure
import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.ShownSetting
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * A stand-in [Destination] of type `managed`, whose cluster the provider runs: a test's managed
 * target, beside the VM fixture `fix`. Its location has a region, as every managed provider's does.
 *
 * @property location where its clusters run
 */
@Serializable
@SerialName(FixtureManagedDestination.TYPE)
data class FixtureManagedDestination(
    override val location: FixtureRegionLocation,
) : Destination {
    override val kind: String
        get() = TYPE

    override val displayName: String
        get() = "Managed fixture"

    override val shown: List<ShownSetting>
        get() = listOf(ShownSetting("region", location.region))

    companion object {
        /** The destination's `type`, and the type of every `managed` fixture below. */
        const val TYPE = "managed"
    }
}

/**
 * The managed fixture's location: one region.
 *
 * @property region the region its clusters run in
 */
@Serializable
@SerialName(FixtureManagedDestination.TYPE)
data class FixtureRegionLocation(
    override val region: String,
) : Location {
    override val displayName: String
        get() = "${FixtureManagedDestination.TYPE} $region"
}

/**
 * The managed fixture's init settings, recorded under `initConfig.target`, so a test can save a
 * managed cluster's state without a real target.
 *
 * @property nodeCount the node count `init` passed
 * @property instanceType the instance type `init` passed
 */
@Serializable
@SerialName(FixtureManagedDestination.TYPE)
data class FixtureInitConfig(
    val nodeCount: Int,
    val instanceType: String,
) : TargetInitConfig {
    override val kind: String
        get() = FixtureManagedDestination.TYPE
}

/**
 * The managed fixture's infrastructure: the one name an `up` records, so a test can show what
 * `down` clears and what a failed `up` leaves for it.
 *
 * @property cluster the provider's name of the cluster
 */
@Serializable
@SerialName(FixtureManagedDestination.TYPE)
data class FixtureInfrastructure(
    val cluster: String,
) : Infrastructure

/** The managed fixture's registrations: its destination, location, init settings and infrastructure. */
val fixtureLifecycleSerializers: SerializersModule =
    SerializersModule {
        polymorphic(Destination::class) { subclass(FixtureManagedDestination::class) }
        polymorphic(Location::class) { subclass(FixtureRegionLocation::class) }
        polymorphic(TargetInitConfig::class) { subclass(FixtureInitConfig::class) }
        polymorphic(Infrastructure::class) { subclass(FixtureInfrastructure::class) }
    }

/**
 * A [ClusterProvisioning] that records each call and does what the test gives it, so a managed
 * command's test decides what the target returns, records and throws.
 *
 * @param settings the init settings for a request; the default records the request's size
 * @param provision what `up` does; it may save names and throw, as a failed `up` does
 */
class FixtureClusterProvisioning(
    private val settings: (ManagedInitRequest) -> ManagedInitSettings = { request ->
        ManagedInitSettings(FixtureInitConfig(request.nodeCount, request.instanceType), Arch.AMD64)
    },
    private val provision: () -> ClusterAccess,
) : ClusterProvisioning {
    private val recordedRequests = mutableListOf<ManagedInitRequest>()

    /** Each request `init` passed, in order. */
    val requests: List<ManagedInitRequest>
        get() = recordedRequests.toList()

    /** How many times `up` provisioned. */
    var provisions: Int = 0
        private set

    override fun initSettings(request: ManagedInitRequest): ManagedInitSettings {
        recordedRequests += request
        return settings(request)
    }

    override fun provision(): ClusterAccess {
        provisions++
        return provision.invoke()
    }
}

/**
 * A [ClusterTeardown] that records each request and returns the outcome the test gives it.
 *
 * @param outcome what a teardown of the request removed and left
 */
class FixtureClusterTeardown(
    private val outcome: (TeardownRequest) -> TeardownOutcome = { TeardownOutcome(removed = listOf("cluster"), remaining = emptyList()) },
) : ClusterTeardown {
    private val recordedRequests = mutableListOf<TeardownRequest>()

    /** Each request `down` passed, in order. */
    val requests: List<TeardownRequest>
        get() = recordedRequests.toList()

    override fun teardown(request: TeardownRequest): TeardownOutcome {
        recordedRequests += request
        return outcome(request)
    }
}

/**
 * [StatusSections] that returns the test's sections for any state.
 *
 * @param sections what the provider says, in order
 */
class FixtureStatusSections(
    private val sections: List<StatusSection>,
) : StatusSections {
    override fun sections(state: ClusterState): List<StatusSection> = sections
}

/**
 * The command module of a stand-in managed target: it binds the three lifecycle ports to the test's
 * fixtures, as a managed target's plugin does. Pass null for a port the target does not bind.
 */
fun fixtureLifecycleModule(
    provisioning: ClusterProvisioning?,
    teardown: ClusterTeardown?,
    status: StatusSections?,
): Module =
    module {
        provisioning?.let { port -> single<ClusterProvisioning> { port } }
        teardown?.let { port -> single<ClusterTeardown> { port } }
        status?.let { port -> single<StatusSections> { port } }
    }
