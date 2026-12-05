package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterS3Path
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
 * directory. Reading a missing object throws, as S3 does.
 */
class InMemoryObjectStore : ObjectStore {
    private val buckets = ConcurrentHashMap<String, ConcurrentHashMap<String, StoredObject>>()

    private class StoredObject(
        val content: ByteArray,
        val modified: Instant,
    )

    private fun bucket(path: ClusterS3Path): ConcurrentHashMap<String, StoredObject> =
        buckets.computeIfAbsent(path.bucket) { ConcurrentHashMap() }

    private fun store(
        path: ClusterS3Path,
        content: ByteArray,
    ) {
        bucket(path)[path.getKey()] = StoredObject(content, Instant.now())
    }

    private fun stored(path: ClusterS3Path): StoredObject = checkNotNull(bucket(path)[path.getKey()]) { "No object at ${path.toUri()}" }

    override fun put(
        localFile: File,
        remotePath: ClusterS3Path,
    ) {
        require(localFile.exists()) { "Local file does not exist: ${localFile.absolutePath}" }
        store(remotePath, localFile.readBytes())
    }

    override fun put(
        content: ByteArray,
        remotePath: ClusterS3Path,
        contentType: String,
    ) = store(remotePath, content.copyOf())

    override fun get(
        remotePath: ClusterS3Path,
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

    override fun get(remotePath: ClusterS3Path): ByteArray = stored(remotePath).content.copyOf()

    override fun list(
        remotePath: ClusterS3Path,
        recursive: Boolean,
    ): List<ObjectStore.FileInfo> {
        val key = remotePath.getKey()
        val prefix = if (key.isEmpty()) "" else "$key/"
        val keys =
            bucket(remotePath)
                .keys
                .filter { it.startsWith(prefix) }
                .sorted()
        if (recursive) return keys.mapNotNull { head(ClusterS3Path.fromKey(remotePath.bucket, it)) }
        val (nested, direct) = keys.partition { it.removePrefix(prefix).contains('/') }
        val directories =
            nested
                .map { prefix + it.removePrefix(prefix).substringBefore('/') }
                .distinct()
                .map { ObjectStore.FileInfo(ClusterS3Path.fromKey(remotePath.bucket, it), 0, "") }
        return direct.mapNotNull { head(ClusterS3Path.fromKey(remotePath.bucket, it)) } + directories
    }

    override fun delete(remotePath: ClusterS3Path) {
        bucket(remotePath).remove(remotePath.getKey())
    }

    override fun head(remotePath: ClusterS3Path): ObjectStore.FileInfo? =
        bucket(remotePath)[remotePath.getKey()]?.let {
            ObjectStore.FileInfo(remotePath, it.content.size.toLong(), it.modified.toString())
        }
}
