package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.configuration.FixtureTargetPlugin
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.aws.AwsTargetPlugin
import com.rustyrazorblade.easydblab.configuration.profile.FixtureDestination
import com.rustyrazorblade.easydblab.configuration.profile.FixtureLocation
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.configuration.profile.fixtureDestinationSerializers
import com.rustyrazorblade.easydblab.events.fixtureEventSerializers
import kotlinx.serialization.modules.plus
import org.koin.core.Koin
import java.io.File

/**
 * A test root whose active profile is on the fixture destination `fix`, beside AWS, with the preview
 * gate set as a test needs it. Declare it before the command under test resolves its bindings.
 */
object PreviewWorkspace {
    /** The `fix` plugin, a preview unless [complete], whose `init` exists unless [initAvailable] is false. */
    fun fixPlugin(
        complete: Boolean = false,
        initAvailable: Boolean = true,
    ): TargetPlugin =
        FixtureTargetPlugin(
            FixtureDestination.TYPE,
            fixtureEventSerializers + fixtureDestinationSerializers,
            complete = complete,
            initAvailable = initAvailable,
            isVm = true,
        )

    /** Declares a registry of AWS and [fix], [gate] as the preview variable, and a saved profile on `fix`. */
    fun declare(
        koin: Koin,
        fix: TargetPlugin,
        gate: String?,
    ) {
        val registry = TargetPlugins(listOf(AwsTargetPlugin(), fix))
        val environment = ProcessEnvironment(listOfNotNull(gate?.let { Constants.Environment.PREVIEW_DESTINATIONS to it }).toMap())
        val store = ProfileStore(koin.get<Context>().profileDir, registry.serializers, SetupBridgeDoubles.NoEarlierProfile)
        store.replace(Profile(email = "user@example.com", destination = FixtureDestination(FixtureLocation("lab"))))
        koin.declare(registry)
        koin.declare(environment)
        koin.declare(PreviewDestinations(environment, registry, koin.get()))
        koin.declare(store)
    }

    /** Every file under [dir] and its bytes, to show that a command changed nothing there. */
    fun snapshot(dir: File): Map<String, List<Byte>> =
        dir
            .walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(dir).path to it.readBytes().toList() }
}
