package com.rustyrazorblade.easydblab.common

import java.io.File

/**
 * The profile files that cannot be read and that matter to the active profile, read at each call.
 *
 * A file matters when the active profile came from that file's source or from a later one, by
 * [ProfileSource] order: a broken `default-profile` is why a `default` profile was chosen, but it
 * changes nothing when `EASY_DB_LAB_PROFILE` named the profile. Both files are read when [problems]
 * is called, never kept, so a file repaired after the process started reads as repaired. It reads
 * them with the readers `StartupProfile` uses, so "cannot be read" has one meaning.
 *
 * @param workspace the absolute workspace directory, which holds `state.local.json`
 * @param userDirectory the user directory, which holds `default-profile`
 */
class ProfileFileCheck(
    private val workspace: File,
    private val userDirectory: File,
) {
    /** Every file that cannot be read and matters to [active], workspace first. */
    fun problems(active: ActiveProfile): List<ProfileSourceProblem> =
        listOf(
            ProfileSource.WORKSPACE to { WorkspaceLocalStateFile(workspace).read() },
            ProfileSource.ACCOUNT_DEFAULT to { AccountDefaultProfile(userDirectory).read() },
        ).filter { (source, _) -> active.source >= source }
            .mapNotNull { (source, read) ->
                (read() as? StoredProfileName.Unreadable)?.let { ProfileSourceProblem(source, it.file, it.reason) }
            }
}
