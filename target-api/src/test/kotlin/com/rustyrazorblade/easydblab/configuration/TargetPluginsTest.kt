package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.Event.Cassandra.Starting
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventJson
import com.rustyrazorblade.easydblab.events.FixtureProviderEvent
import kotlinx.serialization.KSerializer
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import kotlin.reflect.KClass

/**
 * The [TargetPlugins] registry: it merges the plugins' serializers, and it fails at load, naming the
 * culprits, on no plugin, a shared type, a shared serial name or subclass, a serial name or class
 * that a neutral event holds, a shared contextual or default serializer, a default deserializer that the
 * core adds, a services line with no class, and a plugin that cannot be built.
 */
class TargetPluginsTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `the merged serializers read every plugin's location and event`() {
        val plugins = TargetPlugins(listOf(StubPlugin(FAKE_TYPE, fakeStateSerializers), FixtureTargetPlugin(isVm = true)))
        val json =
            Json {
                serializersModule = plugins.serializers
                classDiscriminator = "type"
            }
        val envelope = EventEnvelope(event = FixtureProviderEvent("h"), timestamp = "t", commandName = null)

        val location = json.decodeFromString(PolymorphicSerializer(Location::class), """{"type":"fake","region":"r1"}""")

        assertThat(location).isEqualTo(FakeLocation("r1"))
        assertThat(EventJson(plugins.serializers).let { it.decode(it.encode(envelope)) }).isEqualTo(envelope)
        assertThat(plugins.types).containsExactlyInAnyOrder(FAKE_TYPE, FixtureTargetPlugin.TYPE)
    }

    @Test
    fun `two plugins with one type fail, naming both classes`() {
        assertThatThrownBy { TargetPlugins(listOf(StubPlugin("same"), OtherStubPlugin("same"))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'same'")
            .hasMessageContaining(StubPlugin::class.java.name)
            .hasMessageContaining(OtherStubPlugin::class.java.name)
    }

    @Test
    fun `no plugin fails, from a list and from a class loader that lists none`() {
        assertThatThrownBy { TargetPlugins(emptyList()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("No target plugin")
        withServices { loader ->
            assertThatThrownBy { TargetPlugins.load(loader) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("No target plugin")
                .hasMessageContaining(loader.toString())
        }
    }

    @Test
    fun `a services line that names a missing class fails the load, naming the class`() {
        withServices(MISSING_PLUGIN) { loader ->
            assertThatThrownBy { TargetPlugins.load(loader) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining(MISSING_PLUGIN)
        }
    }

    @Test
    fun `one contextual serializer in two plugins fails, naming both plugins and the class`() {
        val contextual = SerializersModule { contextual(Tag::class, Tag.serializer()) }

        assertThatThrownBy { TargetPlugins(listOf(StubPlugin("a", contextual), OtherStubPlugin("b", contextual))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("contextual serializer for ${Tag::class.qualifiedName}")
            .hasMessageContaining(StubPlugin::class.java.name)
            .hasMessageContaining(OtherStubPlugin::class.java.name)
    }

    @Test
    fun `one default deserializer in two plugins fails, naming both plugins and the base class`() {
        val defaulting = SerializersModule { polymorphicDefaultDeserializer(First.Shape::class) { null } }

        assertThatThrownBy { TargetPlugins(listOf(StubPlugin("a", defaulting), OtherStubPlugin("b", defaulting))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("default deserializer for ${First.Shape::class.qualifiedName}")
            .hasMessageContaining(StubPlugin::class.java.name)
            .hasMessageContaining(OtherStubPlugin::class.java.name)
    }

    @Test
    fun `a plugin default deserializer for a target base class fails, naming the plugin, core and the base class`() {
        val defaults = listOf(defaulting(Location::class), defaulting(Infrastructure::class), defaulting(TargetInitConfig::class))

        defaults.forEach { (base, module) ->
            assertThatThrownBy { TargetPlugins(listOf(StubPlugin("a", module))) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("default deserializer for ${base.qualifiedName} is registered by both ${TargetPlugins.CORE}")
                .hasMessageContaining(StubPlugin::class.java.name)
        }
    }

    /** [base] with a module that gives it a default deserializer. */
    private fun <T : Any> defaulting(base: KClass<T>): Pair<KClass<T>, SerializersModule> =
        base to SerializersModule { polymorphicDefaultDeserializer(base) { null } }

    @Test
    fun `one subclass under two serial names in two plugins fails, naming both plugins and the class`() {
        val square = SerializersModule { polymorphic(First.Shape::class) { subclass(FirstSquare::class) } }
        val renamed = SerializersModule { polymorphic(First.Shape::class) { subclass(FirstSquare::class, RenamedSquareSerializer) } }

        assertThatThrownBy { TargetPlugins(listOf(StubPlugin("a", square), OtherStubPlugin("b", renamed))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("subclass ${FirstSquare::class.qualifiedName} of ${First.Shape::class.qualifiedName}")
            .hasMessageContaining(StubPlugin::class.java.name)
            .hasMessageContaining(OtherStubPlugin::class.java.name)
    }

    @Test
    fun `one serial name in two plugins fails, naming both plugins, the name and the base class in full`() {
        val square = SerializersModule { polymorphic(First.Shape::class) { subclass(FirstSquare::class) } }
        val otherSquare = SerializersModule { polymorphic(First.Shape::class) { subclass(FirstOtherSquare::class) } }

        assertThatThrownBy { TargetPlugins(listOf(StubPlugin("a", square), OtherStubPlugin("b", otherSquare))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'Square' for ${First.Shape::class.qualifiedName}")
            .hasMessageContaining(StubPlugin::class.java.name)
            .hasMessageContaining(OtherStubPlugin::class.java.name)
    }

    @Test
    fun `one serial name under two bases that share a simple name does not clash`() {
        val first = SerializersModule { polymorphic(First.Shape::class) { subclass(FirstSquare::class) } }
        val second = SerializersModule { polymorphic(Second.Shape::class) { subclass(SecondSquare::class) } }

        val plugins = TargetPlugins(listOf(StubPlugin("a", first), OtherStubPlugin("b", second)))

        assertThat(plugins.types).containsExactlyInAnyOrder("a", "b")
    }

    @Test
    fun `a provider event that takes a neutral event's serial name fails, naming the plugin, core and the name`() {
        val shadowing = SerializersModule { polymorphic(Event::class) { subclass(ShadowsMessage::class) } }

        assertThatThrownBy { TargetPlugins(listOf(StubPlugin("a", shadowing))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'Message'")
            .hasMessageContaining(TargetPlugins.CORE)
            .hasMessageContaining(StubPlugin::class.java.name)
    }

    @Test
    fun `a provider event that takes the serial name of a neutral event in a domain fails, naming the name`() {
        val shadowing = SerializersModule { polymorphic(Event::class) { subclass(ShadowsCassandraStarting::class) } }

        assertThatThrownBy { TargetPlugins(listOf(StubPlugin("a", shadowing))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'Cassandra.Starting'")
            .hasMessageContaining(TargetPlugins.CORE)
    }

    @Test
    fun `a neutral event in a domain registered under a second serial name fails, naming the class and core`() {
        val renaming =
            SerializersModule {
                polymorphic(Event::class) { subclass(Starting::class, RenamedStartingSerializer) }
            }

        assertThatThrownBy { TargetPlugins(listOf(StubPlugin("a", renaming))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("subclass ${Starting::class.qualifiedName} of ${Event::class.qualifiedName}")
            .hasMessageContaining(TargetPlugins.CORE)
            .hasMessageContaining(StubPlugin::class.java.name)
    }

    @Test
    fun `a plugin whose constructor throws fails the load, naming its class and the reason`() {
        withServices(ThrowingPlugin::class.java.name) { loader ->
            assertThatThrownBy { TargetPlugins.load(loader) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining(ThrowingPlugin::class.java.name)
                .hasMessageContaining(ThrowingPlugin.REASON)
        }
    }

    @Test
    fun `a plugin listed in META-INF services is loaded and found by its type`() {
        withServices(FixtureTargetPlugin::class.java.name) { loader ->
            val plugins = TargetPlugins.load(loader)

            assertThat(plugins.forType(FixtureTargetPlugin.TYPE)).isInstanceOf(FixtureTargetPlugin::class.java)
        }
    }

    @Test
    fun `an unknown type fails, naming the type and the known types`() {
        val plugins = TargetPlugins(listOf(StubPlugin("b"), OtherStubPlugin("a")))

        assertThatThrownBy { plugins.forType("gcp") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("This version does not know target type 'gcp'. Known types: a, b")
    }

    /** Runs [block] with a class loader whose `META-INF/services` file lists [classNames], and closes the loader after. */
    private fun withServices(
        vararg classNames: String,
        block: (ClassLoader) -> Unit,
    ) {
        if (classNames.isNotEmpty()) {
            val services = File(dir, "META-INF/services/${TargetPlugin::class.java.name}")
            services.parentFile.mkdirs()
            services.writeText(classNames.joinToString("\n", postfix = "\n"))
        }
        URLClassLoader(arrayOf(dir.toURI().toURL()), javaClass.classLoader).use(block)
    }

    /** Holds a base class whose simple name [Second] shares. */
    private object First {
        /** A polymorphic base named `Shape`. */
        interface Shape
    }

    /** Holds a second base class with the simple name `Shape`. */
    private object Second {
        /** A second polymorphic base named `Shape`. */
        interface Shape
    }

    /** A [First.Shape] under the serial name that [SecondSquare] also takes. */
    @Serializable
    @SerialName("Square")
    private data class FirstSquare(
        val side: Int,
    ) : First.Shape

    /** A second [First.Shape] class under the serial name that [FirstSquare] takes. */
    @Serializable
    @SerialName("Square")
    private data class FirstOtherSquare(
        val width: Int,
    ) : First.Shape

    /** [FirstSquare]'s serializer under a second serial name. */
    private object RenamedSquareSerializer : KSerializer<FirstSquare> by FirstSquare.serializer() {
        override val descriptor: SerialDescriptor = SerialDescriptor("RenamedSquare", FirstSquare.serializer().descriptor)
    }

    /** The neutral [Event.Cassandra.Starting]'s serializer under a name no neutral event holds. */
    private object RenamedStartingSerializer : KSerializer<Starting> by Starting.serializer() {
        override val descriptor: SerialDescriptor = SerialDescriptor("Provider.Starting", Starting.serializer().descriptor)
    }

    /** A [Second.Shape] under the serial name that [FirstSquare] also takes. */
    @Serializable
    @SerialName("Square")
    private data class SecondSquare(
        val side: Int,
    ) : Second.Shape

    /** A class that two plugins give a contextual serializer. */
    @Serializable
    private data class Tag(
        val name: String,
    )

    /** A plugin with a chosen type and serializers. */
    private open class StubPlugin(
        type: String,
        serializers: SerializersModule = EmptySerializersModule(),
    ) : FixtureTargetPlugin(type, serializers, isVm = true)

    /** A second plugin class, so a message that names both classes can be told apart. */
    private class OtherStubPlugin(
        type: String,
        serializers: SerializersModule = EmptySerializersModule(),
    ) : StubPlugin(type, serializers)

    /** A provider event that takes the serial name of the neutral [Event.Message]. */
    @Serializable
    @SerialName("Message")
    private data class ShadowsMessage(
        val text: String,
    ) : Event.Provider {
        override fun toDisplayString(): String = text
    }

    /** A provider event that takes the serial name of a neutral event inside the `Cassandra` domain. */
    @Serializable
    @SerialName("Cassandra.Starting")
    private data class ShadowsCassandraStarting(
        val host: String,
    ) : Event.Provider {
        override fun toDisplayString(): String = host
    }

    private companion object {
        /** A class name a services file lists that no jar holds. */
        const val MISSING_PLUGIN = "com.example.missing.MissingTargetPlugin"
    }
}

/** A plugin whose constructor throws, as one whose module is broken would. */
class ThrowingPlugin : TargetPlugin by FixtureTargetPlugin(isVm = true) {
    init {
        error(REASON)
    }

    companion object {
        /** What the constructor throws. */
        const val REASON = "the fixture plugin refuses to load"
    }
}
