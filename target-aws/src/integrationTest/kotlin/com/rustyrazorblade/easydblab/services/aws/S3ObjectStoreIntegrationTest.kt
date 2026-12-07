package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.ObjectStoreFiles
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import java.io.File
import java.nio.file.Path
import java.time.Instant

/**
 * Integration tests for S3ObjectStore using LocalStack.
 *
 * Tests verify that the port's primitives (put, get, list, delete, head) work through real AWS
 * SDK calls against a LocalStack S3 endpoint, and that [ObjectStoreFiles] composes directory
 * transfers and existence checks correctly over the real adapter.
 *
 * Uses the JVM-wide [SharedLocalStack] S3 backend. This class owns a dedicated,
 * class-unique bucket so co-tenant S3 test classes cannot see or clobber its objects.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S3ObjectStoreIntegrationTest {
    private companion object {
        private const val TEST_BUCKET = "s3objectstore-test-bucket"
        private const val RECENT_UPLOAD_SECONDS = 300L
    }

    private lateinit var s3Client: S3Client
    private lateinit var objectStore: S3ObjectStore
    private lateinit var files: ObjectStoreFiles

    @BeforeAll
    fun setupClients() {
        s3Client = LocalStackClients.s3Client()
        SharedLocalStack.createBucket(TEST_BUCKET)
    }

    @BeforeEach
    fun setup() {
        objectStore = S3ObjectStore(s3Client)
        files = ObjectStoreFiles(objectStore, EventBus())
    }

    @Nested
    inner class Put {
        @Test
        fun `a put file is stored with its size`(
            @TempDir tempDir: Path,
        ) {
            val testFile = tempDir.resolve("upload-test.txt").toFile()
            testFile.writeText("hello world")
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("upload/upload-test.txt")

            objectStore.put(testFile, s3Path)

            assertThat(objectStore.head(s3Path)?.size).isEqualTo(testFile.length())
        }

        @Test
        fun `should throw when file does not exist`() {
            val nonexistent = File("/nonexistent/file.txt")
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("upload/nonexistent.txt")

            assertThatThrownBy {
                objectStore.put(nonexistent, s3Path)
            }.isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("does not exist")
        }

        @Test
        fun `put bytes reads back the same bytes`() {
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("upload/bytes.bin")
            val bytes = byteArrayOf(0, 1, -1, 127)

            objectStore.put(bytes, s3Path, "application/octet-stream")

            assertThat(objectStore.get(s3Path)).isEqualTo(bytes)
        }
    }

    @Nested
    inner class Get {
        @Test
        fun `should download file with correct content`(
            @TempDir tempDir: Path,
        ) {
            val sourceFile = tempDir.resolve("source.txt").toFile()
            sourceFile.writeText("download content")
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("download/source.txt")
            objectStore.put(sourceFile, s3Path)

            val downloadPath = tempDir.resolve("downloaded.txt")
            objectStore.get(s3Path, downloadPath)

            assertThat(downloadPath.toFile().readText()).isEqualTo("download content")
        }

        /**
         * EMR re-uploads a step's stderr as the step runs, so a second download of the same key
         * must replace the local copy. Keeping it printed a truncated stderr on every later run.
         */
        @Test
        fun `should replace a local file that already exists with the object's current content`(
            @TempDir tempDir: Path,
        ) {
            val sourceFile = tempDir.resolve("current.txt").toFile()
            sourceFile.writeText("current content, uploaded after the local copy was saved")
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("download/replaced.txt")
            objectStore.put(sourceFile, s3Path)
            val downloadPath = tempDir.resolve("replaced.txt")
            downloadPath.toFile().writeText("stale")

            objectStore.get(s3Path, downloadPath)

            assertThat(downloadPath.toFile().readText()).isEqualTo(sourceFile.readText())
            assertThat(tempDir.toFile().list()).containsExactlyInAnyOrder("current.txt", "replaced.txt")
        }

        @Test
        fun `get of a missing key throws rather than returning empty content`() {
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("download/missing.txt")

            assertThatThrownBy { objectStore.get(s3Path) }.isInstanceOf(NoSuchKeyException::class.java)
        }
    }

    @Nested
    inner class Head {
        @Test
        fun `should return metadata for existing file`(
            @TempDir tempDir: Path,
        ) {
            val testFile = tempDir.resolve("info.txt").toFile()
            testFile.writeText("file info content")
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("info/info.txt")
            objectStore.put(testFile, s3Path)

            val fileInfo = objectStore.head(s3Path)

            assertThat(fileInfo).isNotNull
            assertThat(fileInfo?.path).isEqualTo(s3Path)
            assertThat(fileInfo?.size).isEqualTo(testFile.length())
            // StepStderrReadiness compares it with a step's end time, so it must parse as an instant.
            assertThat(fileInfo?.lastModified?.let(Instant::parse)).isAfter(Instant.now().minusSeconds(RECENT_UPLOAD_SECONDS))
        }

        @Test
        fun `should return null when file does not exist`() {
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("info/nonexistent.txt")

            assertThat(objectStore.head(s3Path)).isNull()
        }

        @Test
        fun `a jar named by its s3 URI is found, and a missing one is not`(
            @TempDir tempDir: Path,
        ) {
            val testFile = tempDir.resolve("app.jar").toFile()
            testFile.writeText("fake jar content")
            objectStore.put(testFile, ClusterStoragePath.root(TEST_BUCKET).resolve("spark/app.jar"))

            assertThat(files.fileExists(S3Uri.parse("s3://$TEST_BUCKET/spark/app.jar"))).isTrue()
            assertThat(files.fileExists(S3Uri.parse("s3://$TEST_BUCKET/spark/nonexistent.jar"))).isFalse()
        }
    }

    @Nested
    inner class ListObjects {
        @Test
        fun `should list uploaded files`(
            @TempDir tempDir: Path,
        ) {
            val file1 = tempDir.resolve("list1.txt").toFile()
            file1.writeText("content1")
            val file2 = tempDir.resolve("list2.txt").toFile()
            file2.writeText("content two")
            val prefix = ClusterStoragePath.root(TEST_BUCKET).resolve("listfiles")
            objectStore.put(file1, prefix.resolve("list1.txt"))
            objectStore.put(file2, prefix.resolve("list2.txt"))

            val listed = objectStore.list(prefix)

            assertThat(listed.map { it.path.getFileName() }).containsExactlyInAnyOrder("list1.txt", "list2.txt")
            assertThat(listed.map { it.size }).containsExactlyInAnyOrder(
                "content1".length.toLong(),
                "content two".length.toLong(),
            )
        }

        @Test
        fun `should return empty list when no files exist`() {
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("listfiles-empty")

            assertThat(objectStore.list(s3Path)).isEmpty()
        }

        @Test
        fun `non-recursive listing returns immediate subdirectory prefixes`(
            @TempDir tempDir: Path,
        ) {
            val file1 = tempDir.resolve("data.txt").toFile()
            file1.writeText("content")
            val prefix = ClusterStoragePath.root(TEST_BUCKET).resolve("nonrecursive")
            objectStore.put(file1, prefix.resolve("backup-a").resolve("data.txt"))
            objectStore.put(file1, prefix.resolve("backup-b").resolve("data.txt"))

            val dirs = objectStore.list(prefix, recursive = false)

            assertThat(dirs.map { it.path.getFileName() }).containsExactlyInAnyOrder("backup-a", "backup-b")
        }
    }

    @Nested
    inner class Delete {
        @Test
        fun `should delete file and verify it is gone`(
            @TempDir tempDir: Path,
        ) {
            val testFile = tempDir.resolve("delete.txt").toFile()
            testFile.writeText("to delete")
            val s3Path = ClusterStoragePath.root(TEST_BUCKET).resolve("delete/delete.txt")
            objectStore.put(testFile, s3Path)
            assertThat(objectStore.head(s3Path)).isNotNull

            objectStore.delete(s3Path)

            assertThat(objectStore.head(s3Path)).isNull()
        }
    }

    @Nested
    inner class DirectoryOperations {
        @Test
        fun `should upload and download directory`(
            @TempDir tempDir: Path,
        ) {
            val uploadDir = tempDir.resolve("upload-dir").toFile()
            uploadDir.mkdirs()
            File(uploadDir, "a.txt").writeText("file a")
            File(uploadDir, "b.txt").writeText("file b content")
            val subDir = File(uploadDir, "sub")
            subDir.mkdirs()
            File(subDir, "c.txt").writeText("file c in subdir")

            val remotePath = ClusterStoragePath.root(TEST_BUCKET).resolve("dir-test")

            val uploadResult = files.uploadDirectory(uploadDir.toPath(), remotePath, showProgress = false)
            assertThat(uploadResult.files).isEqualTo(3)

            val downloadDir = tempDir.resolve("download-dir")
            val downloadResult = files.downloadDirectory(remotePath, downloadDir, showProgress = false)

            assertThat(downloadResult.files).isEqualTo(3)
            assertThat(downloadDir.resolve("a.txt").toFile().readText()).isEqualTo("file a")
            assertThat(downloadDir.resolve("b.txt").toFile().readText()).isEqualTo("file b content")
            assertThat(downloadDir.resolve("sub/c.txt").toFile().readText()).isEqualTo("file c in subdir")
        }

        @Test
        fun `directoryExists is true for a prefix holding files and false for a strict name prefix`(
            @TempDir tempDir: Path,
        ) {
            val testFile = tempDir.resolve("dircheck.txt").toFile()
            testFile.writeText("exists")
            val prefix = ClusterStoragePath.root(TEST_BUCKET).resolve("direxists")
            objectStore.put(testFile, prefix.resolve("dircheck.txt"))

            assertThat(files.directoryExists(prefix)).isTrue()
            assertThat(files.directoryExists(ClusterStoragePath.root(TEST_BUCKET).resolve("direx"))).isFalse()
        }

        @Test
        fun `directoryExists should return false when no files under prefix`() {
            val prefix = ClusterStoragePath.root(TEST_BUCKET).resolve("direxists-empty")

            assertThat(files.directoryExists(prefix)).isFalse()
        }

        @Test
        fun `uploaded content reads back through the real adapter`() {
            val path = ClusterStoragePath.root(TEST_BUCKET).resolve("content/snapshot.json")

            files.uploadContent("""[{"text":"résumé"}]""", path)

            assertThat(files.readContent(path)).isEqualTo("""[{"text":"résumé"}]""")
        }
    }
}
