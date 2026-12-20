package com.rustyrazorblade.easydblab.services.tracing

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import kotlin.math.nextUp
import kotlin.random.Random

/**
 * [SpanBuckets.quantile] and [SpanBuckets.maxBucket]: Prometheus `histogram_quantile`'s rule over the
 * connector's buckets (2 ms to 10 s), with a rank in `+Inf` reported above the top bucket.
 */
class SpanBucketsQuantileTest {
    /**
     * 1000 spans over the connector's bounds. The 10 ms and 5 s buckets are empty (their cumulative
     * count repeats the one below), and one span is above 10 s.
     */
    private val realistic =
        SpanBuckets.of(
            listOf(
                "2" to 100.0,
                "4" to 250.0,
                "6" to 400.0,
                "8" to 500.0,
                "10" to 500.0,
                "50" to 900.0,
                "100" to 930.0,
                "200" to 940.0,
                "400" to 960.0,
                "800" to 980.0,
                "1000" to 985.0,
                "1400" to 988.0,
                "2000" to 998.0,
                "5000" to 998.0,
                "10000" to 999.0,
                "+Inf" to 1000.0,
            ),
        )

    /** Each expected value is `histogram_quantile(q, ...)` worked by hand over [realistic]. */
    @ParameterizedTest(name = "q={0} gives {1} ms")
    @CsvSource(
        // rank 50 in the first bucket: 0 + 2 * 50/100, interpolated from 0.
        "0.05, 1.0",
        // rank 500 equals the 8 ms and 10 ms counts: the first of them, 6 + 2 * 100/100.
        "0.5, 8.0",
        // rank 750 passes the empty 10 ms bucket: 10 + 40 * 250/400.
        "0.75, 35.0",
        // rank 950: 200 + 200 * 10/20.
        "0.95, 300.0",
        // rank 990: 1400 + 600 * 2/10.
        "0.99, 1520.0",
        // rank 0 lands in the first bucket at its lower bound.
        "0.0, 0.0",
    )
    fun `a rank below the top bucket interpolates as histogram_quantile does`(
        q: Double,
        expectedMs: Double,
    ) {
        val quantile = realistic.quantile(q)

        assertThat(quantile).isInstanceOf(SpanDuration.Within::class.java)
        assertThat((quantile as SpanDuration.Within).ms).isCloseTo(expectedMs, within(TOLERANCE))
    }

    @ParameterizedTest(name = "q={0} is above the top bucket")
    @ValueSource(doubles = [0.9999, 1.0])
    fun `a rank in the plus Inf bucket is above the top finite bound`(q: Double) {
        assertThat(realistic.quantile(q)).isEqualTo(SpanDuration.AboveTop(10000.0))
    }

    @Test
    fun `the max bucket is above the top when a span is in plus Inf`() {
        assertThat(realistic.maxBucket).isEqualTo(SpanDuration.AboveTop(10000.0))
    }

    @Test
    fun `the max bucket is the smallest bound that holds every span`() {
        val buckets = SpanBuckets.of(listOf("2" to 3.0, "800" to 10.0, "1000" to 10.0, "+Inf" to 10.0))

        assertThat(buckets.maxBucket).isEqualTo(SpanDuration.Within(800.0))
        assertThat(buckets.quantile(1.0)).isEqualTo(SpanDuration.Within(800.0))
    }

    /**
     * A `+Inf` count summed apart from the top finite bucket can sit above it by float drift. A
     * rise under a relative 1e-12 is no span, as in Prometheus; a larger one is a span above the top.
     */
    @ParameterizedTest(name = "+Inf {0} over 0.6 gives {1}")
    @CsvSource(
        "one ulp, WITHIN",
        "relative 1e-13, WITHIN",
        "relative 1e-9, ABOVE",
    )
    fun `a plus Inf count a float drift above the top bucket holds no span of its own`(
        rise: String,
        expected: String,
    ) {
        val top = 0.6
        val inf =
            when (rise) {
                "one ulp" -> top.nextUp()
                "relative 1e-13" -> top * (1 + 1e-13)
                else -> top * (1 + 1e-9)
            }
        val buckets = SpanBuckets.of(listOf("2" to 0.1, "800" to top, "+Inf" to inf))

        val maxBucket = if (expected == "WITHIN") SpanDuration.Within(800.0) else SpanDuration.AboveTop(800.0)
        assertThat(buckets.maxBucket).isEqualTo(maxBucket)
        assertThat(buckets.quantile(1.0)).isEqualTo(maxBucket)
    }

    @Test
    fun `a first bucket with a small count is a real count, not drift`() {
        val buckets = SpanBuckets.of(listOf("2" to 1e-13, "800" to 1.0, "+Inf" to 1.0))

        assertThat(buckets.buckets.first().cumulative).isEqualTo(1e-13)
    }

    @Test
    fun `consecutive rises under 1e-12 stay at the lower count and the next real rise counts`() {
        val base = 1000.0
        val buckets =
            SpanBuckets.of(
                listOf(
                    "2" to base,
                    "4" to base + 1e-9,
                    "6" to base + 1.5e-9,
                    "8" to 1500.0,
                    "+Inf" to 1500.0,
                ),
            )

        assertThat(buckets.buckets.map { it.cumulative }).containsExactly(base, base, base, 1500.0, 1500.0)
    }

    @Test
    fun `no span or no finite bucket gives no quantile and no max bucket`() {
        val empty = SpanBuckets.of(listOf("2" to 0.0, "10" to 0.0, "+Inf" to 0.0))
        val onlyInf = SpanBuckets.of(listOf("+Inf" to 5.0))
        val noInf = SpanBuckets.of(listOf("2" to 3.0, "10" to 5.0))

        listOf(empty, onlyInf, noInf).forEach { buckets ->
            assertThat(buckets.quantile(MEDIAN)).isNull()
            assertThat(buckets.maxBucket).isNull()
        }
    }

    @ParameterizedTest(name = "q={0} is refused")
    @ValueSource(doubles = [-0.01, 1.01, Double.NaN])
    fun `a quantile outside 0 to 1 is refused`(q: Double) {
        assertThatThrownBy { realistic.quantile(q) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    /**
     * For random histograms over the connector's bounds, the quantile never falls as q rises, a
     * finite one stays within 0 and the top bound, and q = 1 is the max bucket.
     */
    @Test
    fun `quantiles rise with q, stay within the bounds and end at the max bucket`() {
        val random = Random(SEED)
        repeat(CASES) {
            var cumulative = 0.0
            val samples =
                CONNECTOR_BOUNDS.map { le ->
                    cumulative += if (random.nextInt(EMPTY_ONE_IN) == 0) 0.0 else random.nextInt(MAX_PER_BUCKET).toDouble()
                    le to cumulative
                } + ("+Inf" to cumulative + random.nextInt(2))
            val buckets = SpanBuckets.of(samples)
            val values = QS.map { buckets.quantile(it) }

            values.forEach { value ->
                if (value is SpanDuration.Within) assertThat(value.ms).isBetween(0.0, TOP_MS)
            }
            assertThat(values.map(::sortKey)).isSorted()
            assertThat(buckets.quantile(1.0)).isEqualTo(buckets.maxBucket)
        }
    }

    private fun sortKey(value: SpanDuration?): Double =
        when (value) {
            null -> -1.0
            is SpanDuration.Within -> value.ms
            is SpanDuration.AboveTop -> Double.POSITIVE_INFINITY
        }

    private companion object {
        const val TOLERANCE = 1e-9
        const val MEDIAN = 0.5
        const val TOP_MS = 10000.0
        const val SEED = 1356
        const val CASES = 500
        const val EMPTY_ONE_IN = 4
        const val MAX_PER_BUCKET = 50
        val CONNECTOR_BOUNDS =
            listOf("2", "4", "6", "8", "10", "50", "100", "200", "400", "800", "1000", "1400", "2000", "5000", "10000")
        val QS = (0..100).map { it / 100.0 }
    }
}
