package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.compactorlease.LeaseRecord
import com.rustyrazorblade.easydblab.compactorlease.aws.S3ConditionalObjects
import software.amazon.awssdk.services.s3.S3Client

/**
 * Reads the compactor lease document from S3, for [com.rustyrazorblade.easydblab.services.CompactorLeaseReader].
 * It builds a client for the region with [clientIn] and closes it after the read.
 */
fun compactorLeaseFromS3(clientIn: (region: String) -> S3Client): (region: String, bucket: String) -> String? =
    { region, bucket -> clientIn(region).use { S3ConditionalObjects(it, bucket).read(LeaseRecord.KEY)?.content } }
