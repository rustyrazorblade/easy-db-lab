package com.rustyrazorblade.easydblab.common

import java.io.File

/**
 * Whether the user directory's `default-profile` cannot be read and matters to the active profile,
 * read at each call.
 *
 * The file matters when the active profile came from it or from a later source, by [ProfileSource]
 * order: a broken `default-profile` is why a `default` profile was chosen, but it changes nothing
 * when `EASY_DB_LAB_PROFILE` or the workspace's binding named the profile. The file is read when
 * [problem] is called, never kept, so a file repaired after the process started reads as repaired. It
 * reads it with the reader `StartupProfile` uses, so "cannot be read" has one meaning. The
 * workspace's `state.local.json` is the workspace binding's to read, not this check's.
 *
 * @param userDirectory the user directory, which holds `default-profile`
 */
class ProfileFileCheck(
    private val userDirectory: File,
) {
    /** The `default-profile` problem that matters to [active], or null when there is none. */
    fun problem(active: ActiveProfile): ProfileSourceProblem? {
        if (active.source < ProfileSource.ACCOUNT_DEFAULT) return null
        val read = AccountDefaultProfile(userDirectory).read() as? StoredProfileName.Unreadable ?: return null
        return ProfileSourceProblem(ProfileSource.ACCOUNT_DEFAULT, read.file, read.reason, holdsCluster = false, saved = emptyList())
    }
}
