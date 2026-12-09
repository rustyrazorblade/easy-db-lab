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
 * plugins claim one [TargetPlugin.type], or when two owners register one serial name for the same
 * base class. The neutral events are an owner too, named [CORE], so a target event cannot take the
 * name of a neutral one. These checks live here and nowhere else.
 *
 * [forType] is the one place the core looks a target up by its kind.
 *
 * @param plugins the plugins, in the order they were found
 * @throws IllegalStateException when [plugins] is empty, or two of them share a type or a serial name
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
        checkSerialNames(all)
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
        /** The owner of the neutral events' serial names in a clash message. */
        const val CORE = "core"

        /**
         * The plugins that [classLoader] lists in `META-INF/services`.
         *
         * @throws IllegalStateException naming the plugin class when one cannot be built, and as the
         *   constructor does
         */
        fun load(classLoader: ClassLoader = TargetPlugin::class.java.classLoader): TargetPlugins =
            TargetPlugins(
                ServiceLoader
                    .load(TargetPlugin::class.java, classLoader)
                    .stream()
                    .toList()
                    .map(::instantiate),
            )

        private fun instantiate(provider: ServiceLoader.Provider<TargetPlugin>): TargetPlugin =
            try {
                provider.get()
            } catch (e: ServiceConfigurationError) {
                throw IllegalStateException("Cannot load the target plugin ${provider.type().name}: ${(e.cause ?: e).message}", e)
            }

        /** Fails naming both owners and the name when two owners register one serial name for one base class. */
        @OptIn(ExperimentalSerializationApi::class)
        private fun checkSerialNames(plugins: List<TargetPlugin>) {
            val owners = SerialNameOwners()
            Event
                .serializer()
                .descriptor
                .sealedLeafNames()
                .forEach { owners.claim(Event::class, it, CORE) }
            plugins.forEach { plugin -> plugin.serializers.dumpTo(owners.collectorFor(plugin.javaClass.name)) }
        }

        /** The serial name of each leaf of a sealed hierarchy: its descriptor's second element holds one element per leaf. */
        private fun SerialDescriptor.sealedLeafNames(): Iterable<String> = getElementDescriptor(1).elementNames
    }
}

/** Which owner registered each (base class, serial name) pair, failing on a second owner. */
private class SerialNameOwners {
    private val owners = mutableMapOf<Pair<KClass<*>, String>, String>()

    fun claim(
        base: KClass<*>,
        name: String,
        owner: String,
    ) {
        val previous = owners.putIfAbsent(base to name, owner) ?: return
        error("The serial name '$name' for ${base.simpleName} is registered by both $previous and $owner")
    }

    /** A collector that claims every polymorphic registration of a module for [owner]. */
    @OptIn(ExperimentalSerializationApi::class)
    fun collectorFor(owner: String): SerializersModuleCollector =
        object : SerializersModuleCollector {
            override fun <T : Any> contextual(
                kClass: KClass<T>,
                provider: (typeArgumentsSerializers: List<KSerializer<*>>) -> KSerializer<*>,
            ) = Unit

            override fun <Base : Any, Sub : Base> polymorphic(
                baseClass: KClass<Base>,
                actualClass: KClass<Sub>,
                actualSerializer: KSerializer<Sub>,
            ) = claim(baseClass, actualSerializer.descriptor.serialName, owner)

            override fun <Base : Any> polymorphicDefaultSerializer(
                baseClass: KClass<Base>,
                defaultSerializerProvider: (value: Base) -> SerializationStrategy<Base>?,
            ) = Unit

            override fun <Base : Any> polymorphicDefaultDeserializer(
                baseClass: KClass<Base>,
                defaultDeserializerProvider: (className: String?) -> DeserializationStrategy<Base>?,
            ) = Unit
        }
}
