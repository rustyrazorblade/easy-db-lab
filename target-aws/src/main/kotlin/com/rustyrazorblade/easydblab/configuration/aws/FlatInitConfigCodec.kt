package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.InitConfigCodec
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * The AWS target's [InitConfigCodec]: it writes and reads an [InitConfig] in `state.json` as its
 * [FlatInitConfig], so the AWS fields sit flat under `initConfig` beside the neutral ones.
 *
 * It is a codec rather than annotations on [InitConfig] so the neutral class names no AWS type: root
 * binds it in Koin and gives it to `ClusterStateManager`, which registers it as the contextual
 * serializer of [InitConfig]. Phase 4b (#1270) moves the AWS fields under `target` and drops it.
 */
class FlatInitConfigCodec : InitConfigCodec {
    override val descriptor: SerialDescriptor = FlatInitConfig.serializer().descriptor

    /** @throws IllegalStateException when [value]'s target is not AWS, naming its kind */
    override fun serialize(
        encoder: Encoder,
        value: InitConfig,
    ) = encoder.encodeSerializableValue(FlatInitConfig.serializer(), FlatInitConfig.of(value))

    override fun deserialize(decoder: Decoder): InitConfig = decoder.decodeSerializableValue(FlatInitConfig.serializer()).toInitConfig()
}
