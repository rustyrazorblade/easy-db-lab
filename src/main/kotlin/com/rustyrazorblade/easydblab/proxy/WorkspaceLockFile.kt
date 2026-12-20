package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.resolveInWorkspaceForWrite
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/**
 * Opens the workspace lock file [name] for writing, so its holder can take an OS lock on it, without
 * ever following a link at its name. A link found there is removed first
 * ([resolveInWorkspaceForWrite]), and the open itself refuses a link ([LinkOption.NOFOLLOW_LINKS],
 * `O_NOFOLLOW`), so a link planted between the two makes the open fail instead of creating or
 * opening a file outside the workspace.
 *
 * @throws java.nio.file.FileSystemException when a link reappears at [name] before the open
 */
internal fun openWorkspaceLockFile(
    workspace: File,
    name: String,
): FileChannel =
    FileChannel.open(
        resolveInWorkspaceForWrite(workspace, name).toPath(),
        StandardOpenOption.CREATE,
        StandardOpenOption.WRITE,
        LinkOption.NOFOLLOW_LINKS,
    )
