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
    /** The `--name` option of `profile setup`. */
    COMMAND_OPTION("--name", null),

    /** The `EASY_DB_LAB_PROFILE` environment variable; an empty value is the same as unset. */
    ENVIRONMENT(Constants.Environment.PROFILE, null),

    /** The workspace's `state.local.json`, written by `init` and by a VPC restore. */
    WORKSPACE(
        Constants.Workspace.LOCAL_STATE_FILE,
        "It must hold {\"profile\": \"<name>\"}, naming the profile this workspace was set up with; restore it " +
            "in that form. A workspace's profile never changes.",
    ),

    /** The user directory's `default-profile`, written by `profile use`. */
    ACCOUNT_DEFAULT(
        Constants.ConfigPaths.DEFAULT_PROFILE_FILE,
        "Run 'easy-db-lab profile use <name>' to rewrite it.",
    ),

    /** No source named a profile: the built-in `default`. */
    BUILT_IN("the built-in default", null),
    ;

    /**
     * How a user whose active profile came from this source chooses a profile at [location]. A
     * source that outranks `default-profile` makes `profile use` change nothing, so its remedy never
     * offers it. A workspace that holds a `state.json` is bound ([workspaceBound]) and keeps its
     * profile, so only a new workspace helps; a leftover `state.local.json` with no `state.json`
     * binds nothing, and `EASY_DB_LAB_PROFILE` outranks it.
     */
    fun chooseProfileAt(
        location: String,
        workspaceBound: Boolean,
    ): String =
        when (this) {
            ENVIRONMENT ->
                "set ${Constants.Environment.PROFILE} to a profile at $location, or unset it"
            WORKSPACE ->
                if (workspaceBound) {
                    "this workspace's ${Constants.Workspace.LOCAL_STATE_FILE} chooses the profile, and a workspace's " +
                        "profile never changes, so use a new workspace"
                } else {
                    "this workspace's ${Constants.Workspace.LOCAL_STATE_FILE} chooses the profile, so set " +
                        "${Constants.Environment.PROFILE} to a profile at $location, or use a new workspace"
                }
            COMMAND_OPTION, ACCOUNT_DEFAULT, BUILT_IN ->
                "choose a profile at $location with 'easy-db-lab profile use <name>' or ${Constants.Environment.PROFILE}"
        }
}

/**
 * What one profile file held when it was read: nothing, a valid profile name, or something that
 * could not be used. A read never throws, so a bad file never stops the process before a reporter
 * exists; [ProfileFileCheck] turns an [Unreadable] that matters into a [ProfileSourceProblem].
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
 */
data class ProfileSourceProblem(
    val source: ProfileSource,
    val file: File,
    val reason: String,
) {
    init {
        require(source.fileRemedy != null) { "${source.name} is not a file source" }
    }

    /** The problem as one paragraph: the file, the reason and the source's remedy. */
    fun toDisplayString(): String = describe(source, file.absolutePath, reason)

    companion object {
        /** The text of a problem with the file at [path] of [source]: the one wording, which the event shares. */
        fun describe(
            source: ProfileSource,
            path: String,
            reason: String,
        ): String = "The ${source.displayName} file $path cannot be read: $reason\n${source.fileRemedy}"

        /** The text for a workspace that holds a cluster and has no `state.local.json` at [path]: the one wording. */
        fun describeMissingWorkspaceFile(path: String): String =
            "This workspace holds a cluster, but its ${ProfileSource.WORKSPACE.displayName} file $path is missing, " +
                "so no command can tell which profile the workspace was set up with.\n${ProfileSource.WORKSPACE.fileRemedy}"
    }
}
