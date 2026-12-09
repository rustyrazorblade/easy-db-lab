package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.descriptors.getPolymorphicDescriptors
import kotlinx.serialization.modules.SerializersModule
import kotlin.reflect.KClass

/**
 * The words every reader uses for a `type` that this version does not register, such as one a newer
 * release wrote.
 *
 * Only the sentence and the list of known types are shared. Each reader keeps its own frame around
 * the sentence: the profile store names the line and hides a type that could be a secret, and the
 * cluster state names the field.
 */
object UnknownType {
    /** The serial names that [module] registers for the open base class [baseClass], such as `aws` for a destination. */
    @OptIn(ExperimentalSerializationApi::class)
    fun <T : Any> knownTypes(
        module: SerializersModule,
        baseClass: KClass<T>,
    ): Set<String> = module.getPolymorphicDescriptors(PolymorphicSerializer(baseClass).descriptor).map { it.serialName }.toSet()

    /**
     * "this version does not know [noun] [shown]. Known types: a, b", with [known] sorted.
     *
     * @param shown the type as the reader may show it, quoted (`'gcp'`) or a stand-in (`a type`)
     */
    fun sentence(
        noun: String,
        shown: String,
        known: Collection<String>,
    ): String = "this version does not know $noun $shown. Known types: ${known.sorted().joinToString(", ")}"
}
