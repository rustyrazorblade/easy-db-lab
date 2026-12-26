package com.rustyrazorblade.easydblab.common

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/**
 * The workspace facts that belong to the user who made the workspace, not to its cluster:
 * `state.local.json`.
 *
 * A profile name is local to one user, but `state.json` is the cluster's and goes to the object
 * store with every backup, so the name lives here and is never backed up. No shell code reads it.
 *
 * @property profile the name of the profile `init` or a VPC restore ran with
 */
@Serializable
data class WorkspaceLocalState(
    val profile: String,
)

/**
 * Reads and writes a workspace's `state.local.json`.
 *
 * A read never throws: bad JSON, an unknown key, a bad name, a path that leads out of the workspace
 * and every I/O failure are [StoredProfileName.Unreadable], so the process still starts and the check
 * that cares reports it. The reason never holds the file's text, except a key or a name quoted with
 * [ProfileName.quoted].
 *
 * The file binds the workspace to its profile, which never changes, so it is never replaced: [bind]
 * creates it only when no entry holds its name.
 *
 * @property workspace the absolute workspace directory
 */
class WorkspaceLocalStateFile(
    val workspace: File,
) {
    /** The file as the user reads it in a message. It is never opened by this name. */
    val displayFile: File get() = File(workspace, Constants.Workspace.LOCAL_STATE_FILE)

    /** The profile the file names, [StoredProfileName.Absent] when there is no file. */
    fun read(): StoredProfileName =
        try {
            val file = resolveFileInWorkspaceForRead(workspace, Constants.Workspace.LOCAL_STATE_FILE)
            if (!file.exists()) StoredProfileName.Absent else decode(file.readText())
        } catch (e: IOException) {
            unreadable(e.message ?: e::class.java.simpleName)
        } catch (e: IllegalArgumentException) {
            unreadable(e.message ?: e::class.java.simpleName)
        }

    /**
     * Binds the workspace to [name]: creates the file with `CREATE_NEW`, which fails when any entry
     * holds the name, a link included, and never follows a link. The path is resolved with
     * [resolveInWorkspace], which leaves a final link in place, so a binding is never replaced.
     * `SYNC` writes the content to the disk before this returns.
     *
     * @throws FileAlreadyExistsException naming the path when an entry already holds it
     */
    fun bind(name: String) {
        val text = json.encodeToString(WorkspaceLocalState.serializer(), WorkspaceLocalState(requireProfileName(name)))
        val path = resolveInWorkspace(workspace, Constants.Workspace.LOCAL_STATE_FILE).toPath()
        Files
            .newOutputStream(
                path,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                StandardOpenOption.SYNC,
                LinkOption.NOFOLLOW_LINKS,
            ).use {
                it.write("$text\n".toByteArray())
            }
    }

    /**
     * The name in [text], read from the JSON tree so that every reason is built here: a decoder's
     * message holds an excerpt of the file and hints for the developer. A key or a name from the
     * file is quoted with [ProfileName.quoted].
     */
    private fun decode(text: String): StoredProfileName {
        val root =
            try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: return unreadable("it is not a JSON object")
        val unknownKey = root.keys.firstOrNull { it != PROFILE_KEY }
        val name = (root[PROFILE_KEY] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when {
            unknownKey != null -> unreadable("it holds the unknown key ${ProfileName.quoted(unknownKey)}")
            name == null -> unreadable("it holds no \"$PROFILE_KEY\" string")
            ProfileName.isValid(name) -> StoredProfileName.Found(name)
            else -> unreadable(ProfileName.invalidReason(name))
        }
    }

    private fun unreadable(reason: String): StoredProfileName = StoredProfileName.Unreadable(displayFile, reason)

    private companion object {
        /** The one key of [WorkspaceLocalState]. */
        const val PROFILE_KEY = "profile"

        val json = Json { ignoreUnknownKeys = false }
    }
}
