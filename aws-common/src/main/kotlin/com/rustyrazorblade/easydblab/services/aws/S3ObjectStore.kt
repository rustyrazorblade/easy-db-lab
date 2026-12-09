package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.providers.aws.RetryUtil
import com.rustyrazorblade.easydblab.services.ObjectStore
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * The AWS S3 adapter of the [ObjectStore] port.
 *
 * Every primitive (both puts, both gets, list, delete and head) runs under the AWS retry policy
 * ([RetryUtil]: up to three attempts with exponential backoff, on a 5xx service error only). A 4xx
 * error, a client-side SDK failure and a missing key are not retried. Listings page through every
 * result, so a prefix with more than 1000 objects is listed whole.
 *
 * @property s3Client The S3 client every call goes through
 * @property retryConfig The retry policy every primitive runs under; tests pass one with no wait
 */
class S3ObjectStore(
    private val s3Client: S3Client,
    private val retryConfig: RetryConfig = RetryUtil.createAwsRetryConfig<Any>(),
) : ObjectStore {
    private val log = KotlinLogging.logger {}

    override fun put(
        localFile: File,
        remotePath: ClusterStoragePath,
    ) {
        require(localFile.exists()) {
            "Local file does not exist: ${localFile.absolutePath}"
        }
        val request = putRequest(remotePath).build()
        withRetry("s3-upload") {
            s3Client.putObject(request, localFile.toPath())
            log.info { "Uploaded ${localFile.name} to ${uriOf(remotePath)}" }
        }
    }

    override fun put(
        content: ByteArray,
        remotePath: ClusterStoragePath,
        contentType: String,
    ) {
        val request = putRequest(remotePath).contentType(contentType).build()
        withRetry("s3-upload-content") {
            s3Client.putObject(request, RequestBody.fromBytes(content))
            log.info { "Uploaded content (${content.size} bytes) to ${uriOf(remotePath)}" }
        }
    }

    override fun get(
        remotePath: ClusterStoragePath,
        localPath: Path,
    ) {
        val request = getRequest(remotePath)
        // The SDK will not write over an existing file, and a copy saved earlier can be stale (EMR
        // re-uploads a running step's logs), so download beside the target and move it into place.
        val partial = localPath.resolveSibling(".${localPath.fileName}.${UUID.randomUUID()}.part")
        try {
            withRetry("s3-download") {
                Files.deleteIfExists(partial)
                s3Client.getObject(request, partial)
            }
            Files.move(partial, localPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            log.info { "Downloaded ${uriOf(remotePath)} to $localPath" }
        } finally {
            Files.deleteIfExists(partial)
        }
    }

    override fun get(remotePath: ClusterStoragePath): ByteArray {
        val request = getRequest(remotePath)
        return withRetry("s3-get-bytes") { s3Client.getObjectAsBytes(request).asByteArray() }
    }

    override fun list(
        remotePath: ClusterStoragePath,
        recursive: Boolean,
    ): List<ObjectStore.FileInfo> {
        // remotePath is a directory: list under "<key>/", never "<key>", or a sibling whose name
        // begins with this one (tenant `acme-dev` beside `acme`) is listed as well.
        val key = remotePath.getKey()
        val prefix = if (key.isEmpty()) "" else "$key/"
        val request =
            ListObjectsV2Request
                .builder()
                .bucket(remotePath.bucket)
                .prefix(prefix)
                .apply { if (!recursive) delimiter("/") }
                .build()

        // The paginator is lazy: flatMap reads every page inside the retry, so a failed page
        // restarts the listing instead of escaping the retry halfway through.
        return withRetry("s3-list") {
            s3Client.listObjectsV2Paginator(request).flatMap { response ->
                val objects =
                    response.contents().orEmpty().map { s3Object ->
                        ObjectStore.FileInfo(
                            path = ClusterStoragePath.fromKey(remotePath.bucket, s3Object.key()),
                            size = s3Object.size(),
                            lastModified = s3Object.lastModified().toString(),
                        )
                    }
                val directories =
                    response.commonPrefixes().orEmpty().map { common ->
                        ObjectStore.FileInfo(ClusterStoragePath.fromKey(remotePath.bucket, common.prefix()), size = 0, lastModified = "")
                    }
                objects + directories
            }
        }
    }

    override fun delete(remotePath: ClusterStoragePath) {
        val request =
            DeleteObjectRequest
                .builder()
                .bucket(remotePath.bucket)
                .key(remotePath.getKey())
                .build()
        withRetry("s3-delete") {
            s3Client.deleteObject(request)
            log.info { "Deleted ${uriOf(remotePath)}" }
        }
    }

    override fun head(remotePath: ClusterStoragePath): ObjectStore.FileInfo? {
        val request =
            HeadObjectRequest
                .builder()
                .bucket(remotePath.bucket)
                .key(remotePath.getKey())
                .build()
        // A missing key is an answer, not a failure: it is caught outside the retry so it is
        // never retried.
        return try {
            val response = withRetry("s3-head") { s3Client.headObject(request) }
            ObjectStore.FileInfo(
                path = remotePath,
                size = response.contentLength(),
                lastModified = response.lastModified().toString(),
            )
        } catch (_: NoSuchKeyException) {
            null
        } catch (e: S3Exception) {
            log.warn { "S3 error reading object metadata: ${e.message}" }
            throw e
        }
    }

    override fun uriOf(path: ClusterStoragePath): String = S3Uri.of(path)

    override fun parseUri(uri: String): ClusterStoragePath? = if (S3Uri.isS3Uri(uri)) S3Uri.parse(uri) else null

    private fun putRequest(remotePath: ClusterStoragePath): PutObjectRequest.Builder =
        PutObjectRequest
            .builder()
            .bucket(remotePath.bucket)
            .key(remotePath.getKey())

    private fun getRequest(remotePath: ClusterStoragePath): GetObjectRequest =
        GetObjectRequest
            .builder()
            .bucket(remotePath.bucket)
            .key(remotePath.getKey())
            .build()

    private fun <T> withRetry(
        name: String,
        call: () -> T,
    ): T = Retry.decorateSupplier(Retry.of(name, retryConfig), call).get()
}
