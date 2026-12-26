package com.rustyrazorblade.easydblab.configuration.profile

import com.rustyrazorblade.easydblab.common.ProfileName
import kotlinx.serialization.modules.SerializersModule
import java.io.File

/**
 * The profiles saved under `profiles/`: the names `profile use` may bind a directory to or make the account default.
 *
 * A profile is saved when its directory has a valid profile name and its [ProfileStore] is set up.
 * The list creates nothing, so asking about a name never makes its directory. It names no
 * destination type: the composition supplies the serializers and the earlier file's reader.
 *
 * @param profilesDir the directory that holds one directory per profile
 */
class SavedProfiles(
    private val profilesDir: File,
    private val serializers: SerializersModule,
    private val legacyReader: LegacyProfileReader,
) {
    /** The saved profile names, sorted. */
    fun names(): List<String> =
        profilesDir
            .listFiles { file -> file.isDirectory && ProfileName.isValid(file.name) }
            .orEmpty()
            .filter { ProfileStore(it, serializers, legacyReader).isSetup() }
            .map { it.name }
            .sorted()
}
