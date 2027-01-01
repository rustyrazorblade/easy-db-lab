package com.rustyrazorblade.easydblab.common

/**
 * The profile one run of the CLI uses, and where its name came from. `Main` resolves it once, before
 * the Koin graph exists, and the graph holds it as a value; no code reads `EASY_DB_LAB_PROFILE` after.
 * `profile setup --name` names it after the parse, and the CLI then runs once more over that profile.
 *
 * It holds no file fact: every check on `state.local.json` (the workspace binding) or
 * `default-profile` ([ProfileFileCheck]) reads the file at the time of the check.
 *
 * @property name the profile's name, a valid profile name
 * @property source the source that named it
 */
data class ActiveProfile(
    val name: String,
    val source: ProfileSource,
) {
    init {
        requireProfileName(name)
    }

    companion object {
        /** The profile when no source names one. */
        val BUILT_IN = ActiveProfile(Constants.ConfigPaths.BUILT_IN_PROFILE, ProfileSource.BUILT_IN)
    }
}

/**
 * Chooses the startup profile from its sources, in the order [ProfileSource] declares them:
 * `EASY_DB_LAB_PROFILE`, the workspace profile, the account default, then `default`. The first
 * source that names a profile wins. It picks the startup sources only: [ProfileSource.COMMAND_OPTION]
 * is named after the parse, by `profile setup --name`, never here.
 *
 * A pure function of its inputs: it reads no file and no variable. A bad name from the variable is a
 * refusal, because the user typed it; a file that cannot be used falls through to the next source,
 * and the check of that file reports it where it matters.
 */
object ProfileResolver {
    /**
     * What the sources hold.
     *
     * @property environmentValue the value of `EASY_DB_LAB_PROFILE`, or null; empty is the same as unset
     * @property workspace what `state.local.json` held
     * @property accountDefault what `default-profile` held
     */
    data class Sources(
        val environmentValue: String?,
        val workspace: StoredProfileName,
        val accountDefault: StoredProfileName,
    )

    /** The result: the active profile, or a refusal of a name the user typed. */
    sealed interface Resolution {
        /** The active profile. */
        data class Resolved(
            val profile: ActiveProfile,
        ) : Resolution

        /** A typed name is not a valid profile name; [message] is one line with the source, the rule and the remedy. */
        data class Refused(
            val message: String,
        ) : Resolution
    }

    /** The first source in [ProfileSource] order that names a profile. */
    fun resolve(sources: Sources): Resolution = ProfileSource.entries.firstNotNullOf { source -> candidate(source, sources) }

    /** What [source] decides, or null when it names no profile and the next source decides. */
    private fun candidate(
        source: ProfileSource,
        sources: Sources,
    ): Resolution? =
        when (source) {
            // Named only after the parse, by `profile setup --name`.
            ProfileSource.COMMAND_OPTION -> null
            ProfileSource.ENVIRONMENT ->
                sources.environmentValue?.ifEmpty { null }?.let {
                    typed(it, source, "set it to a valid name, or unset it; a profile directory with this name must be renamed too")
                }
            ProfileSource.WORKSPACE -> stored(sources.workspace, source)
            ProfileSource.ACCOUNT_DEFAULT -> stored(sources.accountDefault, source)
            ProfileSource.BUILT_IN -> Resolution.Resolved(ActiveProfile.BUILT_IN)
        }

    private fun typed(
        name: String,
        source: ProfileSource,
        remedy: String,
    ): Resolution =
        when {
            ProfileName.isValid(name) -> Resolution.Resolved(ActiveProfile(name, source))
            else ->
                Resolution.Refused(
                    "${source.displayName} ${ProfileName.quoted(name)} is not a valid profile name (${ProfileName.RULE}); $remedy.",
                )
        }

    private fun stored(
        read: StoredProfileName,
        source: ProfileSource,
    ): Resolution? =
        when (read) {
            is StoredProfileName.Found -> Resolution.Resolved(ActiveProfile(read.name, source))
            StoredProfileName.Absent, is StoredProfileName.Unreadable -> null
        }
}
