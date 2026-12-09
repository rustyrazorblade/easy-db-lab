package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.NeutralKoinTest
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.providers.aws.RetryUtil
import com.rustyrazorblade.easydblab.services.ObjectStore
import io.github.resilience4j.retry.RetryConfig
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import software.amazon.awssdk.core.ResponseBytes
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectResponse
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectResponse
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectResponse
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.S3Object
import software.amazon.awssdk.services.s3.paginators.ListObjectsV2Iterable
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/**
 * Unit tests for S3ObjectStore error handling behavior that can't be tested with LocalStack.
 *
 * For core CRUD operations, see S3ObjectStoreIntegrationTest which uses LocalStack.
 */
class S3ObjectStoreTest : NeutralKoinTest() {
    private lateinit var mockS3Client: S3Client
    private lateinit var objectStore: ObjectStore

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single {
                    mock<S3Client>().also {
                        mockS3Client = it
                    }
                }
                // The AWS policy's predicate, without its backoff, so a retry costs no real time.
                single<ObjectStore> {
                    S3ObjectStore(
                        get(),
                        RetryConfig
                            .from<Any>(RetryUtil.createAwsRetryConfig<Any>())
                            .intervalFunction { 0L }
                            .build(),
                    )
                }
            },
        )

    @Test
    fun `put of a file throws on an S3 error`(
        @TempDir tempDir: Path,
    ) {
        val testFile = tempDir.resolve("test.jar").toFile()
        testFile.writeText("test content")
        val s3Path = ClusterStoragePath.root("test-bucket").spark().resolve("test.jar")

        objectStore = get()

        whenever(mockS3Client.putObject(any<PutObjectRequest>(), any<Path>()))
            .thenThrow(
                S3Exception
                    .builder()
                    .message("Access Denied")
                    .statusCode(403)
                    .build(),
            )

        assertThatThrownBy {
            objectStore.put(testFile, s3Path)
        }.isInstanceOf(S3Exception::class.java)
    }

    @Test
    fun `head rethrows a server error instead of reporting the object missing`() {
        val s3Path = ClusterStoragePath.root("test-bucket").spark().resolve("test.jar")

        objectStore = get()

        whenever(mockS3Client.headObject(any<HeadObjectRequest>()))
            .thenThrow(
                S3Exception
                    .builder()
                    .message("Service Unavailable")
                    .statusCode(503)
                    .build(),
            )

        assertThatThrownBy {
            objectStore.head(s3Path)
        }.isInstanceOf(S3Exception::class.java)
    }

    @Test
    fun `get to a file rethrows SdkClientException`(
        @TempDir tempDir: Path,
    ) {
        val s3Path = ClusterStoragePath.root("test-bucket").spark().resolve("test.jar")
        val localPath = tempDir.resolve("downloaded.jar")

        objectStore = get()

        val sdkException =
            SdkClientException
                .builder()
                .message("Some other error")
                .build()

        whenever(mockS3Client.getObject(any<GetObjectRequest>(), any<Path>()))
            .thenThrow(sdkException)

        assertThatThrownBy {
            objectStore.get(s3Path, localPath)
        }.isInstanceOf(SdkClientException::class.java)
    }

    @Test
    fun `get to a file throws on an S3 error`(
        @TempDir tempDir: Path,
    ) {
        val s3Path = ClusterStoragePath.root("test-bucket").spark().resolve("test.jar")
        val localPath = tempDir.resolve("downloaded.jar")

        objectStore = get()

        whenever(mockS3Client.getObject(any<GetObjectRequest>(), any<Path>()))
            .thenThrow(
                S3Exception
                    .builder()
                    .message("Internal Server Error")
                    .statusCode(500)
                    .build(),
            )

        assertThatThrownBy {
            objectStore.get(s3Path, localPath)
        }.isInstanceOf(S3Exception::class.java)
    }

    private fun serviceUnavailable(): S3Exception =
        S3Exception
            .builder()
            .message("Service Unavailable")
            .statusCode(503)
            .build() as S3Exception

    @Test
    fun `get of bytes retries a server error and returns the content`() {
        val s3Path = ClusterStoragePath.root("test-bucket").resolve("state.json")
        objectStore = get()

        whenever(mockS3Client.getObjectAsBytes(any<GetObjectRequest>()))
            .thenThrow(serviceUnavailable())
            .thenReturn(ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), "content".toByteArray()))

        assertThat(objectStore.get(s3Path)).isEqualTo("content".toByteArray())
    }

    @Test
    fun `list retries a server error on a page and returns the whole listing`() {
        val s3Path = ClusterStoragePath.root("test-bucket").resolve("backup")
        objectStore = get()

        // The real paginator, so a failure happens while the pages are read, as it does in S3.
        whenever(mockS3Client.listObjectsV2Paginator(any<ListObjectsV2Request>()))
            .thenAnswer { ListObjectsV2Iterable(mockS3Client, it.getArgument(0)) }
        whenever(mockS3Client.listObjectsV2(any<ListObjectsV2Request>()))
            .thenThrow(serviceUnavailable())
            .thenReturn(
                ListObjectsV2Response
                    .builder()
                    .contents(
                        S3Object
                            .builder()
                            .key("backup/a.txt")
                            .size(3)
                            .lastModified(Instant.EPOCH)
                            .build(),
                    ).isTruncated(false)
                    .build(),
            )

        assertThat(objectStore.list(s3Path).map { it.path.getKey() }).containsExactly("backup/a.txt")
    }

    @Test
    fun `head retries a server error and returns the object's metadata`() {
        val s3Path = ClusterStoragePath.root("test-bucket").resolve("state.json")
        objectStore = get()

        whenever(mockS3Client.headObject(any<HeadObjectRequest>()))
            .thenThrow(serviceUnavailable())
            .thenReturn(
                HeadObjectResponse
                    .builder()
                    .contentLength(7)
                    .lastModified(Instant.EPOCH)
                    .build(),
            )

        assertThat(objectStore.head(s3Path)?.size).isEqualTo(7)
    }

    @Test
    fun `head reports a missing key as null after one call, without retrying`() {
        val s3Path = ClusterStoragePath.root("test-bucket").resolve("missing.json")
        objectStore = get()

        whenever(mockS3Client.headObject(any<HeadObjectRequest>()))
            .thenThrow(NoSuchKeyException.builder().statusCode(404).build())

        assertThat(objectStore.head(s3Path)).isNull()
        verify(mockS3Client, times(1)).headObject(any<HeadObjectRequest>())
    }

    @Test
    fun `put of a file retries a server error and stores the file`(
        @TempDir tempDir: Path,
    ) {
        val testFile = tempDir.resolve("test.jar").toFile().apply { writeText("jar") }
        val s3Path = ClusterStoragePath.root("test-bucket").spark().resolve("test.jar")
        objectStore = get()

        whenever(mockS3Client.putObject(any<PutObjectRequest>(), any<Path>()))
            .thenThrow(serviceUnavailable())
            .thenReturn(PutObjectResponse.builder().build())

        objectStore.put(testFile, s3Path)

        verify(mockS3Client, times(2)).putObject(any<PutObjectRequest>(), any<Path>())
    }

    @Test
    fun `put of bytes retries a server error and stores the content`() {
        val s3Path = ClusterStoragePath.root("test-bucket").resolve("state.json")
        objectStore = get()

        whenever(mockS3Client.putObject(any<PutObjectRequest>(), any<RequestBody>()))
            .thenThrow(serviceUnavailable())
            .thenReturn(PutObjectResponse.builder().build())

        objectStore.put("{}".toByteArray(), s3Path, "application/json")

        verify(mockS3Client, times(2)).putObject(any<PutObjectRequest>(), any<RequestBody>())
    }

    @Test
    fun `get to a file retries a server error, writes the content and leaves no partial file`(
        @TempDir tempDir: Path,
    ) {
        val s3Path = ClusterStoragePath.root("test-bucket").spark().resolve("test.jar")
        val localPath = tempDir.resolve("downloaded.jar")
        objectStore = get()

        whenever(mockS3Client.getObject(any<GetObjectRequest>(), any<Path>()))
            .thenThrow(serviceUnavailable())
            .thenAnswer {
                Files.writeString(it.getArgument<Path>(1), "jar")
                GetObjectResponse.builder().build()
            }

        objectStore.get(s3Path, localPath)

        assertThat(localPath).hasContent("jar")
        assertThat(tempDir.toFile().list()).containsExactly("downloaded.jar")
    }

    @Test
    fun `delete retries a server error`() {
        val s3Path = ClusterStoragePath.root("test-bucket").resolve("state.json")
        objectStore = get()

        whenever(mockS3Client.deleteObject(any<DeleteObjectRequest>()))
            .thenThrow(serviceUnavailable())
            .thenReturn(DeleteObjectResponse.builder().build())

        objectStore.delete(s3Path)

        verify(mockS3Client, times(2)).deleteObject(any<DeleteObjectRequest>())
    }
}
