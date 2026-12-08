package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Writes an [Instant] in `state.json` as its ISO-8601 text (`2026-12-01T10:00:00.120Z`), the form
 * `state.json` has always held, and reads it back.
 *
 * kotlinx.serialization has no serializer for `java.time` types, so the cluster state names this one
 * for each [Instant] it holds.
 */
object InstantIsoSerializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.rustyrazorblade.easydblab.configuration.Instant", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: Instant,
    ) = encoder.encodeString(value.toString())

    /** @throws SerializationException when the text is not an ISO-8601 instant, naming the text */
    override fun deserialize(decoder: Decoder): Instant {
        val text = decoder.decodeString()
        return try {
            Instant.parse(text)
        } catch (e: DateTimeParseException) {
            throw SerializationException("'$text' is not an ISO-8601 instant", e)
        }
    }
}
