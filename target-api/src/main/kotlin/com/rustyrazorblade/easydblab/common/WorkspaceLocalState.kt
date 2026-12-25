package com.rustyrazorblade.easydblab.common

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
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
 * that cares reports it. A write replaces the file by an atomic rename, so a reader sees a whole old
 * file or a whole new one, and a link at the name is replaced, never followed.
 *
 * @param workspace the absolute workspace directory
 */
class WorkspaceLocalStateFile(
    private val workspace: File,
) {
    /** The file as the user reads it in a message; never opened by this name. */
    val displayFile: File get() = File(workspace, Constants.Workspace.LOCAL_STATE_FILE)

    /** The profile the file names, [StoredProfileName.Absent] when there is no file. */
    fun read(): StoredProfileName =
        try {
            val file = resolveFileInWorkspaceForRead(workspace, Constants.Workspace.LOCAL_STATE_FILE)
            if (!file.exists()) {
                StoredProfileName.Absent
            } else {
                named(file, json.decodeFromString(WorkspaceLocalState.serializer(), file.readText()).profile)
            }
        } catch (e: IOException) {
            unreadable(e)
        } catch (e: SerializationException) {
            unreadable(e)
        } catch (e: IllegalArgumentException) {
            unreadable(e)
        }

    /** Records [name] as the workspace's profile. */
    fun write(name: String) {
        val text = json.encodeToString(WorkspaceLocalState.serializer(), WorkspaceLocalState(requireProfileName(name)))
        resolveInWorkspaceForWrite(workspace, Constants.Workspace.LOCAL_STATE_FILE).writeTextAtomically("$text\n")
    }

    private fun named(
        file: File,
        name: String,
    ): StoredProfileName =
        when {
            ProfileName.isValid(name) -> StoredProfileName.Found(name)
            else -> StoredProfileName.Unreadable(file, "it names '$name', which is not a valid profile name (${ProfileName.RULE})")
        }

    /** The failure's own message: a decode failure names the key or the position, never the file's text. */
    private fun unreadable(e: Exception): StoredProfileName =
        StoredProfileName.Unreadable(
            displayFile,
            e.message ?: e::class.java.simpleName,
        )

    private companion object {
        val json = Json { ignoreUnknownKeys = false }
    }
}
