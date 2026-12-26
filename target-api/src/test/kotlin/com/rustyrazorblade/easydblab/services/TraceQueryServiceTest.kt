package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.TimeWindow
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant

/** The trace port's own rules: a request's limit, a found trace's spans, and what its failures tell the user. */
class TraceQueryServiceTest {
    private val window = TimeWindow(Instant.parse("2026-12-19T17:00:00Z"), Instant.parse("2026-12-19T18:00:00Z"))

    @Test
    fun `a request with no positive limit is refused`() {
        assertThatThrownBy { TraceSearchRequest(TraceCriteria.Native("{ }"), window, 0, TraceOrder.ANY) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("0")
    }

    @Test
    fun `a found trace with no span is refused`() {
        assertThatThrownBy { TraceLookup.Found(TraceDetail("0af7651916cd43dd8448eb211c80319c", emptyList())) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("0af7651916cd43dd8448eb211c80319c")
    }

    @Test
    fun `a backend error names the backend, the status and the body's first line`() {
        assertThat(BackendReadException.BackendError("Tempo", "search", 400, "bad query", "{ }").message)
            .isEqualTo("Tempo search failed with status 400: bad query")
        assertThat(BackendReadException.Unreachable("Tempo", "search", IOException("Connection refused")).message)
            .isEqualTo("Could not reach Tempo: Connection refused")
        assertThat(BackendReadException.TimedOut("Tempo", "search").message).isEqualTo("Tempo search timed out")
    }
}
