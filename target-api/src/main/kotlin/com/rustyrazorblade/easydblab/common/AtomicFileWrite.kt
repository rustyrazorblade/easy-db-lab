package com.rustyrazorblade.easydblab.common

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Replaces this file's content with [text] in one step, so a concurrent reader sees either the old
 * content or the new content and never a partial file.
 *
 * The text goes to a unique temporary file in this file's own directory, which keeps the rename on
 * one file system, and that file is renamed over this one. Two writers never share a temporary file,
 * so the last rename wins. A failure leaves no temporary file behind. On a POSIX file system the
 * temporary file is readable by its owner only before any text goes in, so a secret is never
 * readable by another user, whatever the target's mode; [beforeRename] may widen it. The JDK
 * already makes a temporary file 0600; the attribute is explicit so that no change of the call drops it.
 *
 * @param beforeRename runs on the staged file before the rename, for example to make it executable;
 *   an exception from it aborts the write
 */
fun File.writeTextAtomically(
    text: String,
    beforeRename: (File) -> Unit = {},
) {
    val directory = absoluteFile.parentFile
    directory.mkdirs()
    val staged = createOwnerOnly(directory.toPath(), ".$name.", ".tmp").toFile()
    try {
        staged.writeText(text)
        beforeRename(staged)
        Files.move(staged.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        staged.delete()
    }
}

/** Makes an empty temporary file in [directory], with mode 0600 from the start where the file system has POSIX modes. */
private fun createOwnerOnly(
    directory: Path,
    prefix: String,
    suffix: String,
): Path =
    when {
        "posix" in directory.fileSystem.supportedFileAttributeViews() ->
            Files.createTempFile(
                directory,
                prefix,
                suffix,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
            )
        else -> Files.createTempFile(directory, prefix, suffix)
    }
