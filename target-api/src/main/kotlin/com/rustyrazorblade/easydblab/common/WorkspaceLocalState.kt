package com.rustyrazorblade.easydblab.common

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException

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
 * [ProfileName.quoted]. A write replaces the file by an atomic rename, so a reader sees a whole old
 * file or a whole new one, and a link at the name is replaced, never followed.
 *
 * @param workspace the absolute workspace directory
 */
class WorkspaceLocalStateFile(
    private val workspace: File,
) {
    /**
     * The file as the user reads it in a message. It is never opened by this name; only a delete that
     * does not follow links, such as the cleanup after a failed `state.json` save, uses it.
     */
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

    /** Records [name] as the workspace's profile. */
    fun write(name: String) {
        val text = json.encodeToString(WorkspaceLocalState.serializer(), WorkspaceLocalState(requireProfileName(name)))
        resolveInWorkspaceForWrite(workspace, Constants.Workspace.LOCAL_STATE_FILE).writeTextAtomically("$text\n")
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
