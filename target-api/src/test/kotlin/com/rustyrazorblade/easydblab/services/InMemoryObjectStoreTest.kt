package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The in-memory [ObjectStore]: the primitives whose S3 semantics (a directory listing that stops at
 * `/`, a sibling prefix that is not listed, a missing object that cannot be read) a test relying on
 * it would otherwise get wrong.
 */
class InMemoryObjectStoreTest {
    private val store = InMemoryObjectStore()
    private val root = ClusterStoragePath.root("bucket")

    private fun put(
        key: String,
        content: String,
    ) = store.put(content.toByteArray(), root.resolve(key), "text/plain")

    @Test
    fun `listing a directory skips a sibling whose name starts with it`() {
        put("mimir/acme/one", "a")
        put("mimir/acme-dev/two", "b")

        val listed = store.list(root.resolve("mimir/acme")).map { it.path.getKey() }

        assertThat(listed).containsExactly("mimir/acme/one")
    }

    @Test
    fun `a non-recursive listing rolls nested objects up into their directory`() {
        put("mimir/acme/block/meta.json", "a")
        put("mimir/top.json", "b")

        val listed = store.list(root.resolve("mimir"), recursive = false).map { it.path.getKey() }

        assertThat(listed).containsExactlyInAnyOrder("mimir/top.json", "mimir/acme")
    }

    @Test
    fun `a deleted object has no metadata and cannot be read`() {
        val path = root.resolve("reports/doc.md")
        put("reports/doc.md", "doc")

        store.delete(path)

        assertThat(store.head(path)).isNull()
        assertThatThrownBy { store.get(path) }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `a URI of its own scheme reads as S3's does, and one with no bucket is refused`() {
        assertThat(store.parseUri("mem://bucket//a/b/")).isEqualTo(root.resolve("a/b"))
        assertThat(store.parseUri("mem://bucket")).isEqualTo(root)
        assertThat(store.parseUri("s3://bucket/a")).isNull()
        assertThatThrownBy { store.parseUri("mem://") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { store.parseUri("mem:///key") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `head reports the stored size`() {
        put("reports/doc.md", "four")

        assertThat(store.head(root.resolve("reports/doc.md"))?.size).isEqualTo(4L)
    }

    @Test
    fun `a file put then got to disk keeps its bytes`(
        @TempDir dir: Path,
    ) {
        val bytes = byteArrayOf(0, 1, -1, 127)
        val source = dir.resolve("source.bin").also { Files.write(it, bytes) }
        val path = root.resolve("blobs/source.bin")

        store.put(source.toFile(), path)
        store.get(path, dir.resolve("copy.bin"))

        assertThat(dir.resolve("copy.bin")).hasBinaryContent(bytes)
    }
}
