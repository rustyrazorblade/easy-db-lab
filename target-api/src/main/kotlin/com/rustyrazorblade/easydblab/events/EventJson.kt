package com.rustyrazorblade.easydblab.events

import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule

/**
 * The JSON form of an [EventEnvelope], as Redis subscribers read it.
 *
 * It is built on the serializers of every loaded target, so an [Event.Provider] that a target
 * registers is written and read like a neutral event. Root binds one instance in Koin from the
 * target registry; there is no static form, so a caller that would miss the target events does not
 * compile. One [Json] is shared, and it is safe to use from many threads.
 *
 * @param serializers the targets' registrations; an empty module knows the neutral events only
 */
class EventJson(
    serializers: SerializersModule,
) {
    private val json =
        Json {
            serializersModule = serializers
            classDiscriminator = "type"
            encodeDefaults = true
        }

    /** [envelope] as one line of JSON. */
    fun encode(envelope: EventEnvelope): String = json.encodeToString(EventEnvelope.serializer(), envelope)

    /**
     * The envelope in [text].
     *
     * @throws kotlinx.serialization.SerializationException when [text] is not an envelope, or names
     *   an event type that neither the neutral events nor a loaded target registers
     */
    fun decode(text: String): EventEnvelope = json.decodeFromString(EventEnvelope.serializer(), text)
}
