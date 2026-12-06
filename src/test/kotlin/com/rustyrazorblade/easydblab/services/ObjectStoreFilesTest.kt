package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * [ObjectStoreFiles] over the real [InMemoryObjectStore]: the directory transfers, string content
 * and existence checks it composes from the port's primitives.
 */
class ObjectStoreFilesTest {
    private val store = InMemoryObjectStore()
    private val events = mutableListOf<Event>()
    private val eventBus =
        EventBus().apply {
            addListener(
                object : EventListener {
                    override fun onEvent(envelope: EventEnvelope) {
                        events += envelope.event
                    }

                    override fun close() = Unit
                },
            )
        }
    private val files = ObjectStoreFiles(store, eventBus)
    private val root = ClusterStoragePath.root("bucket")

    @TempDir
    lateinit var dir: Path

    private fun write(
        relative: String,
        content: String,
    ): Path = dir.resolve(relative).also { Files.createDirectories(it.parent) }.also { Files.writeString(it, content) }

    @Test
    fun `a directory with nested paths round trips through upload and download`() {
        write("source/top.txt", "top")
        write("source/a/b/deep.txt", "deep")

        val uploaded = files.uploadDirectory(dir.resolve("source"), root.resolve("backup"))
        val downloaded = files.downloadDirectory(root.resolve("backup"), dir.resolve("copy"))

        assertThat(store.list(root.resolve("backup")).map { it.path.getKey() })
            .containsExactlyInAnyOrder("backup/top.txt", "backup/a/b/deep.txt")
        assertThat(uploaded).isEqualTo(ObjectStoreFiles.DirectoryTransfer(files = 2, bytes = 7))
        assertThat(downloaded).isEqualTo(ObjectStoreFiles.DirectoryTransfer(files = 2, bytes = 7))
        assertThat(dir.resolve("copy/top.txt")).hasContent("top")
        assertThat(dir.resolve("copy/a/b/deep.txt")).hasContent("deep")
    }

    @Test
    fun `an empty directory uploads nothing and downloads into a new empty directory`() {
        Files.createDirectories(dir.resolve("empty"))

        val uploaded = files.uploadDirectory(dir.resolve("empty"), root.resolve("nothing"))
        val downloaded = files.downloadDirectory(root.resolve("nothing"), dir.resolve("restored"))

        assertThat(uploaded.files).isZero()
        assertThat(downloaded.files).isZero()
        assertThat(dir.resolve("restored")).isEmptyDirectory()
    }

    @Test
    fun `downloading a directory leaves out a sibling whose name starts with it`() {
        files.uploadContent("mine", root.resolve("k8s/a.yaml"))
        files.uploadContent("other", root.resolve("k8s-old/b.yaml"))

        val downloaded = files.downloadDirectory(root.resolve("k8s"), dir.resolve("k8s"))

        assertThat(downloaded.files).isEqualTo(1)
        assertThat(dir.resolve("k8s").toFile().list()).containsExactly("a.yaml")
    }

    @Test
    fun `uploading a path that is not a directory fails before anything is stored`() {
        val file = write("plain.txt", "x")

        assertThatThrownBy { files.uploadDirectory(file, root.resolve("backup")) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("not a directory")
        assertThat(store.list(root.resolve("backup"))).isEmpty()
    }

    @Test
    fun `a directory exists only on a key boundary, not on a strict prefix of another name`() {
        files.uploadContent("x", root.resolve("foobar/x"))

        assertThat(files.directoryExists(root.resolve("foo"))).isFalse()
        assertThat(files.directoryExists(root.resolve("foobar"))).isTrue()
    }

    @Test
    fun `a file exists only at its exact key`() {
        files.uploadContent("x", root.resolve("foobar/x"))

        assertThat(files.fileExists(root.resolve("foobar/x"))).isTrue()
        assertThat(files.fileExists(root.resolve("foobar"))).isFalse()
    }

    @Test
    fun `uploaded content reads back as the same string, non-ASCII included`() {
        val path = root.resolve("grafana/annotations/acme/snapshot.json")
        val content = """[{"text":"résumé ✓"}]"""

        files.uploadContent(content, path)

        assertThat(files.readContent(path)).isEqualTo(content)
        assertThat(store.head(path)?.size).isEqualTo(content.toByteArray(Charsets.UTF_8).size.toLong())
    }

    @Test
    fun `reading a missing key fails instead of returning empty content`() {
        assertThatThrownBy { files.readContent(root.resolve("missing.json")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("missing.json")
    }

    @Test
    fun `a file upload with progress is reported before and after, and without progress not at all`() {
        val local = write("app.jar", "jar")

        files.uploadFile(local.toFile(), root.resolve("spark/app.jar"), showProgress = true)
        files.uploadFile(local.toFile(), root.resolve("spark/quiet.jar"), showProgress = false)

        assertThat(events).containsExactly(
            Event.S3.Uploading("app.jar", "mem://bucket/spark/app.jar"),
            Event.S3.UploadComplete("mem://bucket/spark/app.jar"),
        )
        assertThat(files.fileExists(root.resolve("spark/quiet.jar"))).isTrue()
    }

    @Test
    fun `a file download with progress is reported before and after`() {
        files.uploadContent("jar", root.resolve("spark/app.jar"))
        val local = dir.resolve("app.jar")

        files.downloadFile(root.resolve("spark/app.jar"), local, showProgress = true)

        assertThat(events).containsExactly(
            Event.S3.Downloading("mem://bucket/spark/app.jar", local.toString()),
            Event.S3.DownloadComplete(local.toString()),
        )
        assertThat(local).hasContent("jar")
    }

    @Test
    fun `a file download without progress emits no events`() {
        files.uploadContent("jar", root.resolve("spark/app.jar"))
        val local = dir.resolve("app.jar")

        files.downloadFile(root.resolve("spark/app.jar"), local, showProgress = false)

        assertThat(events).isEmpty()
        assertThat(local).hasContent("jar")
    }

    @Test
    fun `a directory upload with progress reports the file count before and after`() {
        write("source/a.txt", "a")
        write("source/nested/b.txt", "b")

        files.uploadDirectory(dir.resolve("source"), root.resolve("backup"), showProgress = true)

        assertThat(events).containsExactly(
            Event.S3.DirectoryUploadFound(2, "mem://bucket/backup"),
            Event.S3.DirectoryUploadComplete(2, "mem://bucket/backup"),
        )
    }

    @Test
    fun `a directory upload without progress emits no events`() {
        write("source/a.txt", "a")

        val uploaded = files.uploadDirectory(dir.resolve("source"), root.resolve("backup"), showProgress = false)

        assertThat(events).isEmpty()
        assertThat(uploaded.files).isEqualTo(1)
    }

    @Test
    fun `a directory download with progress reports the object count and the target`() {
        files.uploadContent("a", root.resolve("backup/a.txt"))
        files.uploadContent("b", root.resolve("backup/nested/b.txt"))
        val target = dir.resolve("restored")

        files.downloadDirectory(root.resolve("backup"), target, showProgress = true)

        assertThat(events).containsExactly(
            Event.S3.DirectoryDownloadFound(2),
            Event.S3.DirectoryDownloadComplete(2, target.toString()),
        )
    }

    @Test
    fun `a directory download without progress emits no events`() {
        files.uploadContent("a", root.resolve("backup/a.txt"))

        val downloaded = files.downloadDirectory(root.resolve("backup"), dir.resolve("restored"), showProgress = false)

        assertThat(events).isEmpty()
        assertThat(downloaded.files).isEqualTo(1)
    }
}
