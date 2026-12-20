package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant

/** A [TimeWindow] holds its own rule: a window built by any caller, not only the parser, starts before it ends. */
class TimeWindowTest {
    private val instant = Instant.parse("2026-12-19T18:00:00Z")

    @Test
    fun `a window that ends where it starts is refused`() {
        assertThatThrownBy { TimeWindow(instant, instant) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("must start before it ends")
    }

    @Test
    fun `a window that ends before it starts is refused`() {
        assertThatThrownBy { TimeWindow(instant, instant.minusSeconds(1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
