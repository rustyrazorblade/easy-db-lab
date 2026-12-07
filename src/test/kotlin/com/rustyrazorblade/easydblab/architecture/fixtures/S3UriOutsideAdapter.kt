package com.rustyrazorblade.easydblab.architecture.fixtures

import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.services.aws.S3Uri

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * outside the adapters that renders an `s3://` URI with `S3Uri`. The test imports it alone to prove the
 * rule fails on it.
 */
class S3UriOutsideAdapter {
    fun render(path: ClusterStoragePath): String = S3Uri.of(path)
}
