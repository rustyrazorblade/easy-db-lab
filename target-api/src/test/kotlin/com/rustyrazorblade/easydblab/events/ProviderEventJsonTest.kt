package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.kernel.ProviderErrorKind
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.modules.EmptySerializersModule
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * An [Event.Provider] that a target registers goes through [EventJson] like a neutral event: the
 * sealed serializer of [Event] falls back to the registered module for a class it does not know.
 */
class ProviderEventJsonTest {
    private val eventJson = EventJson(fixtureEventSerializers)

    private fun envelope(event: Event) = EventEnvelope(event = event, timestamp = "2026-12-08T10:00:00Z", commandName = "setup")

    @Test
    fun `a registered provider event is written under its serial name and reads back equal`() {
        val original = envelope(FixtureProviderEvent(host = "api.example", attempt = 2))

        val text = eventJson.encode(original)

        val event =
            Json
                .parseToJsonElement(text)
                .jsonObject
                .getValue("event")
                .jsonObject
        assertThat(event["type"]).isEqualTo(JsonPrimitive(FixtureProviderEvent.SERIAL_NAME))
        assertThat(event["host"]).isEqualTo(JsonPrimitive("api.example"))
        assertThat(eventJson.decode(text)).isEqualTo(original)
    }

    @Test
    fun `a neutral event still reads back equal through the same EventJson`() {
        val original = envelope(Event.Command.ProviderError("Fixture", ProviderErrorKind.UNAVAILABLE, "detail", "remedy"))

        assertThat(eventJson.decode(eventJson.encode(original))).isEqualTo(original)
    }

    @Test
    fun `an EventJson without the registration refuses the provider event`() {
        val neutral = EventJson(EmptySerializersModule())

        assertThatThrownBy { neutral.encode(envelope(FixtureProviderEvent(host = "h"))) }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining(FixtureProviderEvent::class.simpleName)
    }

    @Test
    fun `an envelope naming an event type nobody registers fails to read, naming the type`() {
        val text = """{"event":{"type":"Nobody.Registers"},"timestamp":"t","commandName":null}"""

        assertThatThrownBy { eventJson.decode(text) }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("Nobody.Registers")
    }
}
