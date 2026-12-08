package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The file and directory operations built on the five [ObjectStore] primitives: directory upload
 * and download, string content, existence checks, and the progress events a user sees.
 *
 * It holds no provider code, so every [ObjectStore] adapter gets these for free and none
 * reimplements them. Retries stay in the adapter's primitives. It is also the [ObjectStore] it
 * wraps, by delegation, so a caller that needs a primitive beside these takes this one dependency
 * and can never hold two objects over different stores.
 */
class ObjectStoreFiles(
    private val store: ObjectStore,
    private val eventBus: EventBus,
) : ObjectStore by store {
    /** Uploads [localFile] to [remotePath], emitting the upload events when [showProgress] is set. */
    fun uploadFile(
        localFile: File,
        remotePath: ClusterStoragePath,
        showProgress: Boolean = true,
    ) {
        if (showProgress) eventBus.emit(Event.S3.Uploading(localFile.name, store.uriOf(remotePath)))
        store.put(localFile, remotePath)
        if (showProgress) eventBus.emit(Event.S3.UploadComplete(store.uriOf(remotePath)))
    }

    /** Downloads [remotePath] to [localPath], emitting the download events when [showProgress] is set. */
    fun downloadFile(
        remotePath: ClusterStoragePath,
        localPath: Path,
        showProgress: Boolean = true,
    ) {
        if (showProgress) eventBus.emit(Event.S3.Downloading(store.uriOf(remotePath), localPath.toString()))
        store.get(remotePath, localPath)
        if (showProgress) eventBus.emit(Event.S3.DownloadComplete(localPath.toString()))
    }

    /**
     * Uploads every file under [localDir] to [remotePath], keeping each file's path relative to
     * [localDir].
     *
     * @throws IllegalArgumentException if [localDir] is not a directory
     */
    fun uploadDirectory(
        localDir: Path,
        remotePath: ClusterStoragePath,
        showProgress: Boolean = true,
    ): DirectoryTransfer {
        val dir = localDir.toFile()
        require(dir.isDirectory) {
            "Local directory does not exist or is not a directory: ${localDir.toAbsolutePath()}"
        }
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        if (showProgress) eventBus.emit(Event.S3.DirectoryUploadFound(files.size, store.uriOf(remotePath)))

        files.forEach { store.put(it, remotePath.resolve(localDir.relativize(it.toPath()).toString())) }

        if (showProgress) eventBus.emit(Event.S3.DirectoryUploadComplete(files.size, store.uriOf(remotePath)))
        return DirectoryTransfer(files.size, files.sumOf { it.length() })
    }

    /**
     * Downloads every object under the directory [remotePath] into [localDir], keeping each
     * object's path relative to [remotePath]. [localDir] is created even when there is nothing to
     * download.
     */
    fun downloadDirectory(
        remotePath: ClusterStoragePath,
        localDir: Path,
        showProgress: Boolean = true,
    ): DirectoryTransfer {
        val objects = store.list(remotePath, recursive = true)
        if (showProgress) eventBus.emit(Event.S3.DirectoryDownloadFound(objects.size))

        val target = localDir.toAbsolutePath()
        Files.createDirectories(target)
        val prefixLength = remotePath.getKey().length
        val downloaded =
            objects
                .map {
                    it to
                        it.path
                            .getKey()
                            .substring(prefixLength)
                            .trimStart('/')
                }.filter { (_, relative) -> relative.isNotEmpty() }
                .onEach { (info, relative) ->
                    val localFile = target.resolve(relative)
                    Files.createDirectories(localFile.parent ?: target)
                    store.get(info.path, localFile)
                }.map { (info, _) -> info }

        if (showProgress) eventBus.emit(Event.S3.DirectoryDownloadComplete(downloaded.size, localDir.toString()))
        return DirectoryTransfer(downloaded.size, downloaded.sumOf { it.size })
    }

    /** Uploads [content] to [remotePath] as UTF-8 plain text. */
    fun uploadContent(
        content: String,
        remotePath: ClusterStoragePath,
    ) = store.put(content.toByteArray(Charsets.UTF_8), remotePath, Constants.ObjectStorage.TEXT_CONTENT_TYPE)

    /**
     * The content of [remotePath] as a UTF-8 string.
     *
     * @throws Exception if the object does not exist or the read fails (provider-specific)
     */
    fun readContent(remotePath: ClusterStoragePath): String = store.get(remotePath).toString(Charsets.UTF_8)

    /** Whether an object exists at exactly [remotePath]. */
    fun fileExists(remotePath: ClusterStoragePath): Boolean = store.head(remotePath) != null

    /**
     * Whether any object is under the directory [remotePath]. A sibling whose name begins with the
     * same characters (`foobar/x` beside `foo`) does not count.
     */
    fun directoryExists(remotePath: ClusterStoragePath): Boolean = store.list(remotePath, recursive = true).isNotEmpty()

    /**
     * What a directory transfer moved.
     *
     * @property files The number of files transferred
     * @property bytes Their total size in bytes
     */
    data class DirectoryTransfer(
        val files: Int,
        val bytes: Long,
    )
}
