package com.rustyrazorblade.easydblab.common

import kotlinx.serialization.Serializable
import java.io.File

/**
 * Where the active profile's name came from.
 *
 * The declaration order is the resolution order: [ProfileResolver] walks [entries] in this order and
 * the first source that names a profile wins, and [ProfileFileCheck] compares sources by the same
 * order. The order exists here and nowhere else. It is serializable with its constant names, because
 * it is a field of events that go to Redis.
 *
 * @property displayName the source as the user reads it (`EASY_DB_LAB_PROFILE`, `state.local.json`)
 * @property fileRemedy what repairs this source's file when it cannot be read, for the two sources
 *   that are files; null for a source that is not a file
 */
@Serializable
enum class ProfileSource(
    val displayName: String,
    val fileRemedy: String?,
) {
    /** Named by `profile setup --name`, after the parse; the startup resolution never picks it. */
    COMMAND_OPTION("--name", null),

    /** The `EASY_DB_LAB_PROFILE` environment variable; an empty value is the same as unset. */
    ENVIRONMENT(Constants.Environment.PROFILE, null),

    /**
     * The workspace's `state.local.json`, its binding, written by `init`, `profile use` and a VPC
     * restore. Beside a `state.json` the one remedy is to restore the file with the original name.
     */
    WORKSPACE(
        Constants.Workspace.LOCAL_STATE_FILE,
        "Restore it as {\"profile\": \"<name>\"}, with the name of the profile this workspace was set up with. " +
            "A workspace's profile never changes.",
    ),

    /** The user directory's `default-profile`, written by `profile use --global`. */
    ACCOUNT_DEFAULT(
        Constants.ConfigPaths.DEFAULT_PROFILE_FILE,
        "Run 'easy-db-lab profile use --global <name>' to rewrite it.",
    ),

    /** No source named a profile: the built-in `default`. */
    BUILT_IN("the built-in default", null),
    ;

    /**
     * How a user whose active profile came from this source chooses a profile at [location]. A
     * [bound] directory keeps its profile, so only a new workspace helps. In an unbound one,
     * `profile use <name>` binds the directory, unless `EASY_DB_LAB_PROFILE` names the profile.
     */
    fun chooseProfileAt(
        location: String,
        bound: Boolean,
    ): String =
        when {
            bound ->
                "this directory is bound to its profile, and a workspace's profile never changes, so use a new workspace"
            this == ENVIRONMENT ->
                "set ${Constants.Environment.PROFILE} to a profile at $location, or unset it"
            else ->
                "choose a profile at $location with 'easy-db-lab profile use <name>', which binds this directory, " +
                    "or ${Constants.Environment.PROFILE}"
        }
}

/**
 * What one profile file held when it was read: nothing, a valid profile name, or something that
 * could not be used. A read never throws, so a bad file never stops the process before a reporter
 * exists; [ProfileFileCheck] (for `default-profile`) and the workspace binding (for
 * `state.local.json`) turn an [Unreadable] that matters into a [ProfileSourceProblem].
 */
sealed interface StoredProfileName {
    /** The file does not exist, or holds no name. */
    data object Absent : StoredProfileName

    /** The file names the profile [name], which is a valid profile name. */
    data class Found(
        val name: String,
    ) : StoredProfileName {
        init {
            requireProfileName(name)
        }
    }

    /**
     * The [file] exists but cannot be used, for [reason]. The reason holds no text of the file except
     * a key or a name quoted with [ProfileName.quoted].
     */
    data class Unreadable(
        val file: File,
        val reason: String,
    ) : StoredProfileName
}

/**
 * A profile file that cannot be read, and that matters to the active profile's resolution.
 *
 * @property source the source the file is, [ProfileSource.WORKSPACE] or [ProfileSource.ACCOUNT_DEFAULT]
 * @property file the file that cannot be read
 * @property reason why; it holds no text of the file except a key or a name quoted with [ProfileName.quoted]
 * @property holdsCluster whether the workspace holds a `state.json`. A binding that cannot be read in a
 *   directory with none binds no cluster, so `clean` unbinds it; beside one only the restored file helps.
 * @property saved the saved profile names, which a binding beside a `state.json` names as the clue to
 *   the original name
 */
data class ProfileSourceProblem(
    val source: ProfileSource,
    val file: File,
    val reason: String,
    val holdsCluster: Boolean,
    val saved: List<String>,
) {
    init {
        require(source.fileRemedy != null) { "${source.name} is not a file source" }
    }

    /** The problem as one paragraph: the file, the reason and its remedy. */
    fun toDisplayString(): String = describe(source, file.absolutePath, reason, holdsCluster, saved)

    companion object {
        /** What repairs a binding that cannot be read in a directory that holds no `state.json`. */
        const val UNBIND_REMEDY = "This directory holds no cluster: run 'easy-db-lab clean' here to unbind it."

        /** The text of a problem with the file at [path] of [source]: the one wording, which the event shares. */
        fun describe(
            source: ProfileSource,
            path: String,
            reason: String,
            holdsCluster: Boolean,
            saved: List<String>,
        ): String {
            val remedy =
                when {
                    source != ProfileSource.WORKSPACE -> source.fileRemedy
                    holdsCluster -> restoreBindingRemedy(saved)
                    else -> UNBIND_REMEDY
                }
            return "The ${source.displayName} file $path cannot be read: $reason\n$remedy"
        }

        /**
         * The text for a workspace that holds a cluster and has no `state.local.json` at [path]: the
         * one wording, with the [saved] profile names.
         */
        fun describeMissingWorkspaceFile(
            path: String,
            saved: List<String>,
        ): String =
            "This workspace holds a cluster, but its ${ProfileSource.WORKSPACE.displayName} file $path is missing, " +
                "so no command can tell which profile the workspace was set up with.\n${restoreBindingRemedy(saved)}"

        /** The one remedy for a binding beside a `state.json`: restore it with the original name, one of [saved]. */
        private fun restoreBindingRemedy(saved: List<String>): String = "${ProfileSource.WORKSPACE.fileRemedy} ${savedProfilesLine(saved)}"
    }
}

/** The saved profiles as one sentence, for the events and remedies that list them. */
internal fun savedProfilesLine(saved: List<String>): String =
    when {
        saved.isEmpty() -> "No profile is saved."
        else -> "Saved profiles: ${saved.joinToString(", ")}."
    }
