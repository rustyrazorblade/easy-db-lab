package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * The whole [ObjectStore] in memory, for tests that need a store with real semantics and no S3.
 *
 * Each bucket is a map from object key to its bytes. Listings follow S3's rules: a directory is
 * listed under `<key>/`, and a non-recursive listing rolls nested objects up into their first-level
 * directory. Reading a missing object throws, as S3 does. Its URIs use its own `mem://` scheme, so a
 * test that sees one knows the path was rendered through the store, never by hand.
 */
class InMemoryObjectStore : ObjectStore {
    companion object {
        /** The scheme of this store's URIs. */
        const val SCHEME = "mem://"
    }

    private val buckets = ConcurrentHashMap<String, ConcurrentHashMap<String, StoredObject>>()

    private class StoredObject(
        val content: ByteArray,
        val modified: Instant,
    )

    private fun bucket(path: ClusterStoragePath): ConcurrentHashMap<String, StoredObject> =
        buckets.computeIfAbsent(path.bucket) { ConcurrentHashMap() }

    private fun store(
        path: ClusterStoragePath,
        content: ByteArray,
    ) {
        bucket(path)[path.getKey()] = StoredObject(content, Instant.now())
    }

    private fun stored(path: ClusterStoragePath): StoredObject = checkNotNull(bucket(path)[path.getKey()]) { "No object at ${uriOf(path)}" }

    override fun put(
        localFile: File,
        remotePath: ClusterStoragePath,
    ) {
        require(localFile.exists()) { "Local file does not exist: ${localFile.absolutePath}" }
        store(remotePath, localFile.readBytes())
    }

    override fun put(
        content: ByteArray,
        remotePath: ClusterStoragePath,
        contentType: String,
    ) = store(remotePath, content.copyOf())

    override fun get(
        remotePath: ClusterStoragePath,
        localPath: Path,
    ) {
        // As the S3 adapter does: write beside the target and move it into place, so a link at
        // localPath is replaced, never written through.
        val partial = Files.createTempFile(localPath.toAbsolutePath().parent, ".${localPath.fileName}.", ".part")
        try {
            Files.write(partial, stored(remotePath).content)
            Files.move(partial, localPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(partial)
        }
    }

    override fun get(remotePath: ClusterStoragePath): ByteArray = stored(remotePath).content.copyOf()

    override fun list(
        remotePath: ClusterStoragePath,
        recursive: Boolean,
    ): List<ObjectStore.FileInfo> {
        val key = remotePath.getKey()
        val prefix = if (key.isEmpty()) "" else "$key/"
        val keys =
            bucket(remotePath)
                .keys
                .filter { it.startsWith(prefix) }
                .sorted()
        if (recursive) return keys.mapNotNull { head(ClusterStoragePath.fromKey(remotePath.bucket, it)) }
        val (nested, direct) = keys.partition { it.removePrefix(prefix).contains('/') }
        val directories =
            nested
                .map { prefix + it.removePrefix(prefix).substringBefore('/') }
                .distinct()
                .map { ObjectStore.FileInfo(ClusterStoragePath.fromKey(remotePath.bucket, it), 0, "") }
        return direct.mapNotNull { head(ClusterStoragePath.fromKey(remotePath.bucket, it)) } + directories
    }

    override fun delete(remotePath: ClusterStoragePath) {
        bucket(remotePath).remove(remotePath.getKey())
    }

    override fun uriOf(path: ClusterStoragePath): String = "$SCHEME$path"

    /** Read as [com.rustyrazorblade.easydblab.services.aws.S3Uri.parse] reads `s3://`: a URI of this scheme with no bucket is an error, not a path. */
    override fun parseUri(uri: String): ClusterStoragePath? =
        uri.takeIf { it.startsWith(SCHEME) }?.removePrefix(SCHEME)?.split("/")?.filter { it.isNotBlank() }?.let { segments ->
            require(segments.isNotEmpty()) { "In-memory URI must contain a bucket name: $uri" }
            ClusterStoragePath.fromKey(segments.first(), segments.drop(1).joinToString("/"))
        }

    override fun head(remotePath: ClusterStoragePath): ObjectStore.FileInfo? =
        bucket(remotePath)[remotePath.getKey()]?.let {
            ObjectStore.FileInfo(remotePath, it.content.size.toLong(), it.modified.toString())
        }
}
