package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import java.io.File
import java.nio.file.Path

/**
 * The object storage port: the five primitives every object store has (put, get, list, delete,
 * head), so a second cloud's adapter (Google Cloud Storage, Azure Blob Storage) writes only these.
 *
 * Everything composed from them (directory transfers, string content, existence checks and the
 * progress events) is in [ObjectStoreFiles], which works over any implementation.
 *
 * Paths are [ClusterStoragePath]s: a bucket and a key. An implementation retries every primitive itself
 * on the failures its provider marks transient (for S3, a 5xx service error), never on a missing
 * object or a request the provider rejects, and lets the final failure propagate as its own
 * exception. Callers add no retry for transient failures; a caller may still wait for an object
 * that does not exist yet (EMR uploads step logs late). It emits no events; [ObjectStoreFiles]
 * reports progress.
 */
interface ObjectStore {
    /**
     * Uploads [localFile] to [remotePath], replacing any object there.
     *
     * @throws IllegalArgumentException if [localFile] does not exist
     */
    fun put(
        localFile: File,
        remotePath: ClusterStoragePath,
    )

    /** Uploads [content] to [remotePath] with the given MIME [contentType], replacing any object there. */
    fun put(
        content: ByteArray,
        remotePath: ClusterStoragePath,
        contentType: String,
    )

    /**
     * Downloads [remotePath] to [localPath]. A file already at [localPath] is replaced with the
     * object's current content.
     *
     * @throws Exception if the object does not exist or the download fails (provider-specific)
     */
    fun get(
        remotePath: ClusterStoragePath,
        localPath: Path,
    )

    /**
     * The content of [remotePath].
     *
     * @throws Exception if the object does not exist or the read fails (provider-specific)
     */
    fun get(remotePath: ClusterStoragePath): ByteArray

    /**
     * The objects under the directory [remotePath]: keys under `<key>/`, never a sibling whose
     * name begins with the same characters. A non-recursive listing returns the direct objects and
     * one entry, of size 0, for each first-level subdirectory.
     */
    fun list(
        remotePath: ClusterStoragePath,
        recursive: Boolean = true,
    ): List<FileInfo>

    /** Deletes the object at [remotePath]. */
    fun delete(remotePath: ClusterStoragePath)

    /** The metadata of the object at [remotePath], or null when there is none. */
    fun head(remotePath: ClusterStoragePath): FileInfo?

    /**
     * [path] as this store's URI (`s3://bucket/key` for S3): what a user sees in an event, and
     * what a node or a provider service reads the object by. Only the adapter knows the scheme.
     */
    fun uriOf(path: ClusterStoragePath): String

    /** The path [uri] names when it is one of this store's URIs, else null (a local path, an https URL). */
    fun parseUri(uri: String): ClusterStoragePath?

    /**
     * An object in the store.
     *
     * @property path The object's path
     * @property size Its size in bytes
     * @property lastModified Its last modification time, ISO-8601
     */
    data class FileInfo(
        val path: ClusterStoragePath,
        val size: Long,
        val lastModified: String,
    )
}
