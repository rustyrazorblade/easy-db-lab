package com.rustyrazorblade.easydblab.services.tracing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** [SpanBuckets]: reading `le` bounds, making cumulative counts monotonic, and counting spans above a bound. */
class SpanBucketsTest {
    @Test
    fun `bounds are read from the le strings and sorted by number`() {
        val buckets = SpanBuckets.of(listOf("+Inf" to 9.0, "1400" to 5.0, "2" to 1.0))

        assertThat(buckets.buckets.map { it.le }).containsExactly("2", "1400", "+Inf")
        assertThat(buckets.buckets.map { it.bound }).containsExactly(2.0, 1400.0, Double.POSITIVE_INFINITY)
    }

    @Test
    fun `a dip from mixed scrapes is made monotonic`() {
        val buckets = SpanBuckets.of(listOf("2" to 4.0, "1400" to 3.0, "+Inf" to 6.0))

        assertThat(buckets.buckets.map { it.cumulative }).containsExactly(4.0, 4.0, 6.0)
    }

    @Test
    fun `the plus Inf bucket is the count`() {
        assertThat(SpanBuckets.of(listOf("2" to 1.0, "+Inf" to 7.0)).count).isEqualTo(7.0)
    }

    @Test
    fun `countAtOrAbove counts spans in buckets whose upper bound reaches the bound`() {
        val buckets = SpanBuckets.of(listOf("2" to 1.0, "10" to 4.0, "1400" to 9.0, "+Inf" to 10.0))

        assertThat(buckets.countAtOrAbove(10.0)).isEqualTo(9.0)
        assertThat(buckets.countAtOrAbove(1400.0)).isEqualTo(6.0)
        assertThat(buckets.countAtOrAbove(2.0)).isEqualTo(10.0)
    }

    @Test
    fun `a series with an le that is not a number gives no bucket`() {
        assertThat(SpanBuckets.of(listOf("x" to 1.0, "5" to 2.0)).buckets.map { it.le }).containsExactly("5")
    }
}
