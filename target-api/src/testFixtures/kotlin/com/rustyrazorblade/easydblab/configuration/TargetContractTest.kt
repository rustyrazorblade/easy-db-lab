package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.configuration.profile.SetupFlowLookup
import com.rustyrazorblade.easydblab.configuration.profile.activeTarget
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventJson
import com.rustyrazorblade.easydblab.setup.setupApplication
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaModifier
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File

/**
 * The contract every target module's [TargetPlugin] keeps, run by one subclass per module.
 *
 * Core finds a target only through the plugin's `type`, compares a workspace with its profile only
 * through [Location] equality, and reads a target's events only through the registry's serializers.
 * Each case holds one of those promises for the module's real plugin, loaded the way the tool loads it.
 *
 * The setup cases build the plugin's real setup application on the bridge, and check its setup
 * module with [SetupModuleRules].
 *
 * The event and setup-module cases read only the plugin's own main output, the jar or directory its class was
 * loaded from, so a class elsewhere on the test classpath, such as a test fixture, cannot pass or
 * fail it.  Gradle puts a module's own jar on its test classpath, so that output is often a jar.
 */
abstract class TargetContractTest {
    /** A destination of this module's type, as setup saves it. */
    protected abstract val sampleDestination: Destination

    /** The sample destination's location with one field changed. */
    protected abstract val changedLocation: Location

    /** One instance of each [Event.Provider] class in this module's main classes. */
    protected abstract val providerEventSamples: List<Event.Provider>

    /**
     * How many concrete [Event.Provider] classes this module's main classes hold. It is stated, not
     * counted, so an import that finds no class cannot pass with an empty set.
     */
    protected abstract val expectedProviderEventCount: Int

    /**
     * Whether this module's setup module binds its destination's [ProfileSetupFlow]. AWS does not
     * until its flow moves out of the root.
     */
    protected abstract val bindsSetupFlow: Boolean

    /** Test doubles that replace this module's setup-module bindings that do I/O; none by default. */
    protected open val setupDoubles: Module = module {}

    @TempDir
    lateinit var dir: File

    private val plugins by lazy { TargetPlugins.load() }

    private val plugin by lazy { plugins.forType(sampleDestination.kind) }

    @Test
    fun serviceLoaderFindsThePluginForTheDestinationKind() {
        assertThat(plugins.types).contains(sampleDestination.kind)
        assertThat(plugin.type).isEqualTo(sampleDestination.kind)
    }

    @Test
    fun anEqualCopyOfTheLocationMatchesAndAChangedOneDoesNot() {
        val copy = stateJson().let { it.decodeFromString(LOCATION, it.encodeToString(LOCATION, sampleDestination.location)) }

        assertThat(copy).isNotSameAs(sampleDestination.location)
        assertThat(copy).isEqualTo(sampleDestination.location)
        assertThat(copy.hashCode()).isEqualTo(sampleDestination.location.hashCode())
        assertThat(changedLocation).isNotEqualTo(sampleDestination.location)
    }

    @Test
    fun theActiveTargetDiffersFromATargetAtTheChangedLocation() {
        val active = ProfileAccess { profile() }.activeTarget(PROFILE_NAME)

        assertThat(active).isEqualTo(Target(PROFILE_NAME, sampleDestination.location))
        assertThat(active).isNotEqualTo(Target(PROFILE_NAME, changedLocation))
    }

    @Test
    fun theDestinationRoundTripsThroughTheProfileStore() {
        val store = ProfileStore(File(dir, "profile"), plugins.serializers, SetupBridgeDoubles.NoEarlierProfile)

        store.replace(profile())

        assertThat(store.load()).isEqualTo(profile())
    }

    @Test
    fun theTargetRoundTripsThroughTheClusterStateManager() {
        val manager = ClusterStateManager(File(dir, CLUSTER_STATE), ClusterStateFormat(plugins.serializers, LegacyStateRead { it }))
        val target = Target(PROFILE_NAME, sampleDestination.location)

        manager.replace(ClusterState(name = "contract", target = target))

        assertThat(manager.load().target).isEqualTo(target)
    }

    @Test
    fun everyProviderEventClassIsRegisteredAndRoundTrips() {
        val found = providerEventClasses()
        val eventJson = EventJson(plugins.serializers)

        assertThat(found).hasSize(expectedProviderEventCount)
        assertThat(providerEventSamples.map { it.javaClass.name }).containsExactlyInAnyOrderElementsOf(found)
        assertThat(UnknownType.knownTypes(plugin.serializers, Event::class))
            .containsExactlyInAnyOrderElementsOf(providerEventSamples.map { serialName(it) })
        providerEventSamples.forEach { event ->
            val envelope = EventEnvelope(event = event, timestamp = "2026-01-01T00:00:00Z", commandName = "contract")
            assertThat(eventJson.decode(eventJson.encode(envelope))).describedAs(event.javaClass.name).isEqualTo(envelope)
        }
    }

    /**
     * The plugin's real setup application, built on the bridge over a test root that binds the
     * bridged doubles. The flow is looked up on the setup application only: the test root binds none.
     */
    @Test
    fun theSetupApplicationBuildsOnTheBridgeAndHoldsTheFlowWhenItBindsOne() {
        val root = koinApplication { modules(SetupBridgeDoubles.module(dir, plugins.serializers), setupDoubles) }
        try {
            val setup = setupApplication(plugin, root.koin)
            try {
                if (bindsSetupFlow) {
                    assertThat(SetupFlowLookup.find(plugin.type, setup.koin, root.koin)).isNotNull()
                } else {
                    assertThat(setup.koin.getOrNull<ProfileSetupFlow>(named(plugin.type))).isNull()
                }
            } finally {
                setup.close()
            }
        } finally {
            root.close()
        }
    }

    @Test
    fun noClassTheSetupModuleBuildsIsAKoinComponent() {
        assertThat(SetupModuleRules.koinComponentsBuilt(pluginClasses, plugin.javaClass)).isEmpty()
    }

    @Test
    fun thePluginClassBuildsItsOwnSetupModule() {
        assertThat(SetupModuleRules.buildsItsOwnModule(pluginClasses, plugin.javaClass))
            .describedAs("${plugin.javaClass.name} calls org.koin.dsl.module")
            .isTrue()
    }

    private fun profile() = Profile(email = "contract@example.test", destination = sampleDestination)

    private fun stateJson() =
        Json {
            serializersModule = plugins.serializers
            classDiscriminator = "type"
        }

    private fun serialName(event: Event.Provider): String = serializer(event.javaClass).descriptor.serialName

    /**
     * The names of the concrete [Event.Provider] classes in the plugin's own main output.
     *
     * The scan must hold the plugin's own class, so a scan that reads nothing fails here instead of
     * finding no events.
     */
    private fun providerEventClasses(): List<String> =
        pluginClasses
            .filter { it.isAssignableTo(Event.Provider::class.java) && !it.isInterface && JavaModifier.ABSTRACT !in it.modifiers }
            .map { it.name }

    /** The plugin's own main output, which must hold the plugin's class. */
    private val pluginClasses: JavaClasses by lazy {
        val location = checkNotNull(plugin.javaClass.protectionDomain.codeSource) { "${plugin.javaClass.name} has no code source" }.location
        ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importUrl(location).also { classes ->
            assertThat(classes.contain(plugin.javaClass)).describedAs("the scan of $location holds ${plugin.javaClass.name}").isTrue()
        }
    }

    private companion object {
        const val PROFILE_NAME = "contract"
        val LOCATION = PolymorphicSerializer(Location::class)
    }
}
