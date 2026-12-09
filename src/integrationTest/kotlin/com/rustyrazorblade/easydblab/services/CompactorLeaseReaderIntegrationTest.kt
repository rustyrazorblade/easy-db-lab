package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.LocalStackAws
import com.rustyrazorblade.easydblab.LocalStackS3
import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.compactorlease.LeaseRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * `observability compactor status` reads the real lease document from S3 (LocalStack) in the
 * bucket's region, through the production S3 lease source: an absent lease is
 * [CompactorLease.None], a present one is parsed.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CompactorLeaseReaderIntegrationTest {
    private val empty = "lease-it-empty-${UUID.randomUUID().toString().take(8)}"
    private val held = "lease-it-held-${UUID.randomUUID().toString().take(8)}"
    private val renewedAt = Instant.parse("2026-11-07T18:00:00Z")

    private val regionsAsked = mutableListOf<String>()
    private val source = LocalStackAws.compactorLeaseSource(regionsAsked)

    private val reader =
        CompactorLeaseReader(
            regionOf = { bucket -> source.regionOf(bucket).let { BUCKET_REGION } },
            leaseIn = source::leaseIn,
            clock = FixedClock(renewedAt + 5.seconds),
        )

    /** A clock that always reads [now]. */
    private class FixedClock(
        private val now: Instant,
    ) : Clock {
        override fun now(): Instant = now
    }

    @BeforeAll
    fun prepare() {
        SharedLocalStack.createBucket(empty)
        SharedLocalStack.createBucket(held)
        LocalStackS3.putBytes(held, LeaseRecord.KEY, LeaseRecord("lab-a/pod-1", 7, 120, renewedAt).toJson().encodeToByteArray())
    }

    @Test
    fun `a bucket with no lease reads as none`() {
        assertThat(reader.read(empty)).isEqualTo(CompactorLease.None(BUCKET_REGION))
        assertThat(regionsAsked.last()).isEqualTo(BUCKET_REGION)
    }

    @Test
    fun `a bucket with a lease reads its holder, sequence and age`() {
        val lease = reader.read(held)

        assertThat(lease).isInstanceOf(CompactorLease.Held::class.java)
        lease as CompactorLease.Held
        assertThat(lease.record.holder).isEqualTo("lab-a/pod-1")
        assertThat(lease.record.sequence).isEqualTo(7)
        assertThat(lease.age).isEqualTo(5.seconds)
        assertThat(regionsAsked.last()).describedAs("the region the lease was read in").isEqualTo(BUCKET_REGION)
    }

    private companion object {
        /**
         * The region the bucket lookup reports, unlike LocalStack's own, so a reader that reads in any
         * other region fails. LocalStack serves every region from one endpoint, so the read works.
         */
        const val BUCKET_REGION = "eu-north-1"
    }
}
