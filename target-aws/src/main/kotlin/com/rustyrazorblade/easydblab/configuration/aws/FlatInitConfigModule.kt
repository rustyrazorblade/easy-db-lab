package com.rustyrazorblade.easydblab.configuration.aws

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.SerializerProvider
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.InitConfigCodec

/**
 * The Jackson module that writes and reads an [InitConfig] in `state.json` as its [FlatInitConfig],
 * so the AWS target's fields sit flat under `initConfig` beside the neutral ones.
 *
 * It is a module rather than annotations on [InitConfig] so the neutral class names no AWS type: root
 * binds it in Koin and gives it to `ClusterStateManager`, which registers it on its mapper. Phase 4b
 * (#1270) replaces it with a codec each target supplies.
 */
class FlatInitConfigModule : InitConfigCodec("flat-init-config") {
    init {
        addSerializer(InitConfig::class.java, FlatInitConfigSerializer())
        addDeserializer(InitConfig::class.java, FlatInitConfigDeserializer())
    }

    /** Writes an [InitConfig] as its [FlatInitConfig]. */
    private class FlatInitConfigSerializer : JsonSerializer<InitConfig>() {
        override fun serialize(
            value: InitConfig,
            gen: JsonGenerator,
            serializers: SerializerProvider,
        ) = serializers.defaultSerializeValue(FlatInitConfig.of(value), gen)
    }

    /** Reads an [InitConfig] from its [FlatInitConfig]. */
    private class FlatInitConfigDeserializer : JsonDeserializer<InitConfig>() {
        override fun deserialize(
            p: JsonParser,
            ctxt: DeserializationContext,
        ): InitConfig = ctxt.readValue(p, FlatInitConfig::class.java).toInitConfig()
    }
}
