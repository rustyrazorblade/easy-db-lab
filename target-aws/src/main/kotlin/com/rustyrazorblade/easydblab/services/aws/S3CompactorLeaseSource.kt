package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.compactorlease.LeaseRecord
import com.rustyrazorblade.easydblab.compactorlease.aws.S3ConditionalObjects
import com.rustyrazorblade.easydblab.services.CompactorLeaseSource
import software.amazon.awssdk.services.s3.S3Client

/**
 * The [CompactorLeaseSource] on S3, for [com.rustyrazorblade.easydblab.services.CompactorLeaseReader]:
 * a bucket's region from [bucketRegion], and the lease document read with a client for that region
 * from [clientIn] (on AWS, `RegionalS3Clients.forRegion`), closed after the read.
 */
class S3CompactorLeaseSource(
    private val bucketRegion: BucketRegion,
    private val clientIn: (region: String) -> S3Client,
) : CompactorLeaseSource {
    override fun regionOf(bucket: String): String = bucketRegion.of(bucket)

    override fun leaseIn(
        region: String,
        bucket: String,
    ): String? = clientIn(region).use { S3ConditionalObjects(it, bucket).read(LeaseRecord.KEY)?.content }
}
