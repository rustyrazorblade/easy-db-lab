package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.modules.SerializersModule

/**
 * How `state.json` is written and read: the target serializers and the read of a file from before
 * [Target] existed.
 *
 * [ClusterStateManager] takes it so the neutral manager names no target. Root builds it from the
 * target modules' registrations and its legacy read, and binds it in Koin.
 *
 * @property serializers each target's [Location], [Infrastructure] and [TargetInitConfig] subclasses,
 *   registered under the `type` discriminator
 * @property legacyRead turns a file written before [Target] existed into today's shape
 */
class ClusterStateFormat(
    val serializers: SerializersModule,
    val legacyRead: LegacyStateRead,
)

/**
 * Reads a `state.json` written before [Target] existed, one with no `target` key, into today's shape.
 *
 * A port because only root knows which target such a file was for (every one was on AWS). It runs on
 * the parsed file before decoding, changes only the tree it is given and never writes; the next save
 * records the target it built.
 */
fun interface LegacyStateRead {
    /**
     * [tree] in today's shape when it has no `target` key, else [tree] unchanged.
     *
     * @throws kotlinx.serialization.SerializationException when the file holds too little to build a
     *   target; [ClusterStateManager] adds the file's path to the message
     */
    fun migrate(tree: JsonObject): JsonObject
}
