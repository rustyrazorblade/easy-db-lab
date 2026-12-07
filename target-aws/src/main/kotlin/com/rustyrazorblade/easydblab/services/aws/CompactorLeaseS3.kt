package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.compactorlease.LeaseRecord
import com.rustyrazorblade.easydblab.compactorlease.aws.S3ConditionalObjects
import com.rustyrazorblade.easydblab.providers.aws.RegionalS3Clients
import software.amazon.awssdk.services.s3.S3Client

/**
 * Reads the compactor lease document from S3, for [com.rustyrazorblade.easydblab.services.CompactorLeaseReader].
 * It builds a client for the region with [clientIn] and closes it after the read.
 */
fun compactorLeaseFromS3(clientIn: (region: String) -> S3Client): (region: String, bucket: String) -> String? =
    { region, bucket -> clientIn(region).use { S3ConditionalObjects(it, bucket).read(LeaseRecord.KEY)?.content } }

/**
 * The compactor lease read with a client from [regionalS3] for the bucket's region. Code outside
 * the AWS adapter wires the reader with this form, which names no SDK type.
 */
fun compactorLeaseFromS3(regionalS3: RegionalS3Clients): (region: String, bucket: String) -> String? =
    compactorLeaseFromS3(regionalS3::forRegion)
