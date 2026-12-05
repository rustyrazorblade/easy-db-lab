package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath

/**
 * The `s3://bucket/key` form of a [ClusterStoragePath]: the URI the AWS CLI, EMR and the node
 * scripts read. It lives in the AWS adapter because the scheme is S3's; neutral code renders a path
 * through `ObjectStore.uriOf` and never names the scheme.
 */
object S3Uri {
    private const val SCHEME = "s3://"

    /** `s3://bucket/key`, or `s3://bucket` at the bucket root. */
    fun of(path: ClusterStoragePath): String = "$SCHEME$path"

    /** Whether [value] is an `s3://` URI. */
    fun isS3Uri(value: String): Boolean = value.startsWith(SCHEME)

    /**
     * The path [uri] names.
     *
     * @throws IllegalArgumentException if [uri] is not an `s3://` URI with a bucket
     */
    fun parse(uri: String): ClusterStoragePath {
        require(isS3Uri(uri)) { "S3 URI must start with '$SCHEME': $uri" }
        val segments = uri.removePrefix(SCHEME).split("/").filter { it.isNotBlank() }
        require(segments.isNotEmpty()) { "S3 URI must contain a bucket name: $uri" }
        return ClusterStoragePath.fromKey(segments.first(), segments.drop(1).joinToString("/"))
    }
}
