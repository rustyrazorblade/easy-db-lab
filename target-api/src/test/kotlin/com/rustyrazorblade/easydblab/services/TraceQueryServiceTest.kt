package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant

/** The trace port's own rules: a request's limit, and what its failures tell the user. */
class TraceQueryServiceTest {
    private val window = TimeWindow(Instant.parse("2026-12-19T17:00:00Z"), Instant.parse("2026-12-19T18:00:00Z"))

    @Test
    fun `a request with no positive limit is refused`() {
        assertThatThrownBy { TraceSearchRequest(TraceCriteria.Native("{ }"), window, 0, TraceOrder.ANY) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("0")
    }

    @Test
    fun `a backend error names the backend, the status and the body's first line`() {
        assertThat(TraceSearchException.BackendError("Tempo", 400, "bad query", "{ }").message)
            .isEqualTo("Tempo search failed with status 400: bad query")
        assertThat(TraceSearchException.Unreachable("Tempo", IOException("Connection refused")).message)
            .isEqualTo("Could not reach Tempo: Connection refused")
        assertThat(TraceSearchException.TimedOut("Tempo").message).isEqualTo("Tempo search timed out")
    }
}
