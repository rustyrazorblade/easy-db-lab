package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.LocalStackClients
import com.rustyrazorblade.easydblab.LocalStackS3
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.compactorlease.LeaseRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.UUID

/**
 * The S3 compactor lease source against LocalStack: the bucket's region from `GetBucketLocation`,
 * and the lease document read with a client built for the region it is asked for.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S3CompactorLeaseSourceIntegrationTest {
    private val empty = "lease-src-empty-${UUID.randomUUID().toString().take(8)}"
    private val held = "lease-src-held-${UUID.randomUUID().toString().take(8)}"
    private val lease = """{"holder":"lab-a/pod-1","sequence":7}"""

    private val regionsAsked = mutableListOf<String>()

    private val source =
        S3CompactorLeaseSource(BucketRegion(LocalStackClients.s3Client())) { region ->
            regionsAsked += region
            LocalStackClients.s3Client()
        }

    @BeforeAll
    fun prepare() {
        SharedLocalStack.createBucket(empty)
        SharedLocalStack.createBucket(held)
        LocalStackS3.putBytes(held, LeaseRecord.KEY, lease.encodeToByteArray())
    }

    @Test
    fun `the region of a bucket is the region it was created in`() {
        assertThat(source.regionOf(held)).isEqualTo(SharedLocalStack.region())
    }

    @Test
    fun `a bucket with no lease reads as null`() {
        assertThat(source.leaseIn(SharedLocalStack.region(), empty)).isNull()
    }

    @Test
    fun `a bucket with a lease reads the stored document with a client for the region asked`() {
        assertThat(source.leaseIn("eu-north-1", held)).isEqualTo(lease)
        assertThat(regionsAsked.last()).isEqualTo("eu-north-1")
    }
}
