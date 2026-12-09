package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.events.Event
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.SerializersModuleCollector
import java.util.ServiceConfigurationError
import java.util.ServiceLoader
import kotlin.reflect.KClass

/**
 * Every [TargetPlugin] this build holds, checked once when it is built.
 *
 * Root binds one in Koin from [load]. It fails at once when the build holds no plugin, when two
 * plugins claim one [TargetPlugin.type], or when two owners register one serial name or one subclass
 * for the same base class, one contextual serializer for a class, or one default serializer or
 * deserializer for a base class. The core is an owner too, named [CORE]: it holds the neutral
 * events' serial names and classes, so a target event cannot take the name of a neutral one and a
 * plugin cannot register a neutral event under a second name, and the default
 * deserializers that [ClusterStateManager] adds for the target's types. These checks live here and
 * nowhere else.
 *
 * [forType] is the one place the core looks a target up by its kind; the preview gate (#1331) is its
 * first caller.
 *
 * @param plugins the plugins, in the order they were found
 * @throws IllegalStateException when [plugins] is empty, or two of them share a type or a registration
 */
class TargetPlugins(
    plugins: List<TargetPlugin>,
) {
    /** Every plugin, in the order they were found. */
    val all: List<TargetPlugin> = plugins.toList()

    private val byType: Map<String, TargetPlugin>

    init {
        check(all.isNotEmpty()) { "No target plugin is on the classpath, so the build is missing its target modules." }
        all.groupBy { it.type }.forEach { (type, sharing) ->
            check(sharing.size == 1) { "Two target plugins have type '$type': ${sharing.joinToString(" and ") { it.javaClass.name }}" }
        }
        byType = all.associateBy { it.type }
        checkRegistrations(all)
    }

    /** Every plugin's serializers in one module, for the profile store, the cluster state and [com.rustyrazorblade.easydblab.events.EventJson]. */
    val serializers: SerializersModule = SerializersModule { all.forEach { include(it.serializers) } }

    /** The type of every plugin, such as `aws`. */
    val types: Set<String> get() = byType.keys

    /**
     * The plugin whose [TargetPlugin.type] is [type].
     *
     * @throws IllegalArgumentException naming [type] and the known types when no plugin has it
     */
    fun forType(type: String): TargetPlugin =
        byType[type] ?: throw IllegalArgumentException(
            UnknownType.sentence("target type", "'$type'", byType.keys).replaceFirstChar { it.uppercase() },
        )

    companion object {
        /** The owner of the neutral events' serial names and the core's default deserializers in a clash message. */
        const val CORE = "core"

        /** The base classes whose default deserializer [ClusterStateManager] adds, to report a state that records no `type`. */
        private val CORE_DEFAULT_DESERIALIZERS: List<KClass<*>> = listOf(Location::class, Infrastructure::class, TargetInitConfig::class)

        /**
         * The plugins that [classLoader] lists in `META-INF/services`.
         *
         * The default is the loader of `target-api`, which sees every jar on the CLI's flat classpath,
         * as the distribution's start script builds it. A launch that loads target jars in their own
         * loaders must pass a loader that sees them.
         *
         * @throws IllegalStateException naming the plugin class when one cannot be built, and as the
         *   constructor does
         */
        fun load(classLoader: ClassLoader = TargetPlugin::class.java.classLoader): TargetPlugins =
            TargetPlugins(providers(classLoader).map(::instantiate))

        /** Every provider [classLoader] lists, failing with the reason when a listed class is missing or is not a [TargetPlugin]. */
        private fun providers(classLoader: ClassLoader): List<ServiceLoader.Provider<TargetPlugin>> =
            try {
                ServiceLoader.load(TargetPlugin::class.java, classLoader).stream().toList()
            } catch (e: ServiceConfigurationError) {
                throw IllegalStateException("Cannot list the target plugins: ${e.message}", e)
            }

        private fun instantiate(provider: ServiceLoader.Provider<TargetPlugin>): TargetPlugin =
            try {
                provider.get()
            } catch (e: ServiceConfigurationError) {
                throw IllegalStateException("Cannot load the target plugin ${provider.type().name}: ${(e.cause ?: e).message}", e)
            }

        /** Fails naming both owners and the registration when two owners make one registration that the merged module can hold once. */
        @OptIn(ExperimentalSerializationApi::class)
        private fun checkRegistrations(plugins: List<TargetPlugin>) {
            val owners = RegistrationOwners()
            Event
                .serializer()
                .descriptor
                .sealedLeafNames()
                .forEach { owners.claim(Event::class, it, CORE) }
            Event::class.sealedLeaves().forEach { owners.claimSubclass(Event::class, it, CORE) }
            CORE_DEFAULT_DESERIALIZERS.forEach { owners.claimDefaultDeserializer(it, CORE) }
            plugins.forEach { plugin -> plugin.serializers.dumpTo(owners.collectorFor(plugin.javaClass.name)) }
        }

        /** The serial name of each leaf of a sealed hierarchy: its descriptor's second element holds one element per leaf. */
        private fun SerialDescriptor.sealedLeafNames(): Iterable<String> = getElementDescriptor(1).elementNames

        /** Every concrete class of a sealed hierarchy, through its sealed sub-hierarchies; an open member such as [Event.Provider] has none. */
        private fun KClass<*>.sealedLeaves(): List<KClass<*>> =
            sealedSubclasses.flatMap { sub ->
                when {
                    sub.isSealed -> sub.sealedLeaves()
                    sub.isAbstract -> emptyList()
                    else -> listOf(sub)
                }
            }
    }
}

/**
 * Which owner made each registration that the merged module can hold only once, failing on a second
 * owner: a serial name for a base class, a contextual serializer for a class, and a default
 * serializer or deserializer for a base class.
 */
private class RegistrationOwners {
    private val owners = mutableMapOf<Registration, String>()

    fun claim(
        base: KClass<*>,
        name: String,
        owner: String,
    ) = claim(Registration.SerialName(base, name), owner)

    fun claimSubclass(
        base: KClass<*>,
        actual: KClass<*>,
        owner: String,
    ) = claim(Registration.Subclass(base, actual), owner)

    fun claimDefaultDeserializer(
        base: KClass<*>,
        owner: String,
    ) = claim(Registration.DefaultDeserializer(base), owner)

    private fun claim(
        registration: Registration,
        owner: String,
    ) {
        val previous = owners.putIfAbsent(registration, owner) ?: return
        error("${registration.description} is registered by both $previous and $owner")
    }

    /** A collector that claims every registration of a module for [owner]. */
    @OptIn(ExperimentalSerializationApi::class)
    fun collectorFor(owner: String): SerializersModuleCollector =
        object : SerializersModuleCollector {
            override fun <T : Any> contextual(
                kClass: KClass<T>,
                provider: (typeArgumentsSerializers: List<KSerializer<*>>) -> KSerializer<*>,
            ) = claim(Registration.Contextual(kClass), owner)

            override fun <Base : Any, Sub : Base> polymorphic(
                baseClass: KClass<Base>,
                actualClass: KClass<Sub>,
                actualSerializer: KSerializer<Sub>,
            ) {
                claim(baseClass, actualSerializer.descriptor.serialName, owner)
                claimSubclass(baseClass, actualClass, owner)
            }

            override fun <Base : Any> polymorphicDefaultSerializer(
                baseClass: KClass<Base>,
                defaultSerializerProvider: (value: Base) -> SerializationStrategy<Base>?,
            ) = claim(Registration.DefaultSerializer(baseClass), owner)

            override fun <Base : Any> polymorphicDefaultDeserializer(
                baseClass: KClass<Base>,
                defaultDeserializerProvider: (className: String?) -> DeserializationStrategy<Base>?,
            ) = claim(Registration.DefaultDeserializer(baseClass), owner)
        }
}

/** One registration that a merged [SerializersModule] can hold once, keyed by its kind and class. */
private sealed interface Registration {
    /** How a clash message names the registration. */
    val description: String

    /** A subclass registered under [name] for the polymorphic [base]. */
    data class SerialName(
        val base: KClass<*>,
        val name: String,
    ) : Registration {
        override val description get() = "The serial name '$name' for ${base.simpleName}"
    }

    /** The subclass [actual] registered for the polymorphic [base], under any serial name. */
    data class Subclass(
        val base: KClass<*>,
        val actual: KClass<*>,
    ) : Registration {
        override val description get() = "The subclass ${actual.qualifiedName} of ${base.qualifiedName}"
    }

    /** A contextual serializer for [kClass]. */
    data class Contextual(
        val kClass: KClass<*>,
    ) : Registration {
        override val description get() = "The contextual serializer for ${kClass.qualifiedName}"
    }

    /** The serializer the polymorphic [base] uses for a subclass it does not know. */
    data class DefaultSerializer(
        val base: KClass<*>,
    ) : Registration {
        override val description get() = "The default serializer for ${base.qualifiedName}"
    }

    /** The deserializer the polymorphic [base] uses for a serial name it does not know. */
    data class DefaultDeserializer(
        val base: KClass<*>,
    ) : Registration {
        override val description get() = "The default deserializer for ${base.qualifiedName}"
    }
}
