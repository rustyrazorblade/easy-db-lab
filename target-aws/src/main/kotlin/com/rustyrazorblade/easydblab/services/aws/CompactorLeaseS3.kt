package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.compactorlease.LeaseRecord
import com.rustyrazorblade.easydblab.compactorlease.aws.S3ConditionalObjects
import com.rustyrazorblade.easydblab.services.CompactorLeaseSource
import software.amazon.awssdk.services.s3.S3Client

/**
 * Reads the compactor lease document from S3, for [com.rustyrazorblade.easydblab.services.CompactorLeaseReader].
 * It builds a client for the region with [clientIn] and closes it after the read.
 */
fun compactorLeaseFromS3(clientIn: (region: String) -> S3Client): (region: String, bucket: String) -> String? =
    { region, bucket -> clientIn(region).use { S3ConditionalObjects(it, bucket).read(LeaseRecord.KEY)?.content } }

/**
 * The [CompactorLeaseSource] on S3: a bucket's region from [bucketRegion], and the lease document
 * read by [compactorLeaseFromS3] with a client for that region from [clientIn] (on AWS,
 * `RegionalS3Clients.forRegion`).
 */
class S3CompactorLeaseSource(
    private val bucketRegion: BucketRegion,
    clientIn: (region: String) -> S3Client,
) : CompactorLeaseSource {
    private val read = compactorLeaseFromS3(clientIn)

    override fun regionOf(bucket: String): String = bucketRegion.of(bucket)

    override fun leaseIn(
        region: String,
        bucket: String,
    ): String? = read(region, bucket)
}
