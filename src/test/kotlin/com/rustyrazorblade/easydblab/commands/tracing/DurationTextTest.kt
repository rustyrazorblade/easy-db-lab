package com.rustyrazorblade.easydblab.commands.tracing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Duration

/** The unit and rounding [DurationText] picks for each range of span and trace durations. */
class DurationTextTest {
    @ParameterizedTest(name = "{0} ns prints as {1}")
    @CsvSource(
        "0, 0µs",
        "850000, 850µs",
        "999999, 999µs",
        "1000000, 1.0ms",
        "12500000, 12.5ms",
        "999900000, 999.9ms",
        "999960000, 1.00s",
        "1000000000, 1.00s",
        "2340000000, 2.34s",
        "125000000000, 125.00s",
    )
    fun `each range prints in its own unit`(
        nanos: Long,
        expected: String,
    ) {
        assertThat(DurationText.format(Duration.ofNanos(nanos))).isEqualTo(expected)
    }
}
