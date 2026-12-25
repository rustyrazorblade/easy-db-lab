package com.rustyrazorblade.easydblab.common

import java.io.File
import java.io.IOException

/**
 * Reads and writes the account default profile: `default-profile` in the user directory, one name
 * and a newline. `profile use` writes it; it is the profile of every command that no option,
 * variable or workspace names one for.
 *
 * A read never throws: a bad name and every I/O failure are [StoredProfileName.Unreadable], and a
 * missing or blank file is [StoredProfileName.Absent]. A write replaces the file by an atomic
 * rename, so a reader sees the whole old name or the whole new one.
 *
 * @param userDirectory the easy-db-lab user directory, `~/.easy-db-lab` by default
 */
class AccountDefaultProfile(
    userDirectory: File,
) {
    /** The `default-profile` file. */
    val file: File = File(userDirectory, Constants.ConfigPaths.DEFAULT_PROFILE_FILE)

    /** The profile the file names, [StoredProfileName.Absent] when there is no file or it is blank. */
    fun read(): StoredProfileName =
        try {
            val name = if (file.exists()) file.readText().trim() else ""
            when {
                name.isEmpty() -> StoredProfileName.Absent
                ProfileName.isValid(name) -> StoredProfileName.Found(name)
                else -> StoredProfileName.Unreadable(file, "it names '$name', which is not a valid profile name (${ProfileName.RULE})")
            }
        } catch (e: IOException) {
            StoredProfileName.Unreadable(file, e.message ?: e::class.java.simpleName)
        }

    /** Makes [name] the account default. */
    fun write(name: String) {
        file.writeTextAtomically("${requireProfileName(name)}\n")
    }
}
