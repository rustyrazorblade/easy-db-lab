package com.rustyrazorblade.easydblab.services.tracing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** The one trace-ID normalization that Tempo's search, Mimir's exemplars and `tracing get` share. */
class TraceIdsTest {
    @ParameterizedTest(name = "{0} reads as {1}")
    @CsvSource(
        "0123456789abcdef0123456789abcdef, 0123456789abcdef0123456789abcdef",
        "ABCDEF0123456789ABCDEF0123456789, abcdef0123456789abcdef0123456789",
        "1f, 0000000000000000000000000000001f",
        "0, 00000000000000000000000000000000",
    )
    fun `a trace ID of 1 to 32 hex digits reads as 32 lowercase digits`(
        raw: String,
        expected: String,
    ) {
        assertThat(TraceIds.parse(raw)).isEqualTo(expected)
        assertThat(TraceIds.normalize(raw)).isEqualTo(expected)
    }

    @ParameterizedTest(name = "[{0}] is not a trace ID")
    @CsvSource(
        "xyz",
        "0123456789abcdef0123456789abcdef0",
        "12 34",
        "-1f",
    )
    fun `anything else is not a trace ID`(raw: String) {
        assertThat(TraceIds.parse(raw)).isNull()
    }

    @Test
    fun `an empty string is not a trace ID`() {
        assertThat(TraceIds.parse("")).isNull()
    }
}
