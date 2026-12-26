package com.rustyrazorblade.easydblab.profiling

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

/**
 * Tests for [asprofEventLabel]: the event a session's uploads are labelled with, so a reader can
 * exclude wall-clock sessions that Pyroscope would show as CPU.
 */
class AsprofEventTest {
    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("sessions")
    fun `labels the session by the event it records`(
        args: List<String>,
        expected: String,
    ) {
        assertThat(asprofEventLabel(args)).isEqualTo(expected)
    }

    companion object {
        @JvmStatic
        fun sessions(): Stream<Arguments> =
            Stream.of(
                Arguments.of(emptyList<String>(), "cpu"),
                Arguments.of(listOf("-e", "cpu"), "cpu"),
                Arguments.of(listOf("-e", "wall"), "wall"),
                Arguments.of(listOf("--event", "wall"), "wall"),
                Arguments.of(listOf("-e=wall"), "wall"),
                Arguments.of(listOf("event=wall"), "wall"),
                Arguments.of(listOf("--wall"), "wall"),
                Arguments.of(listOf("--wall", "10ms"), "wall"),
                Arguments.of(listOf("wall=10ms"), "wall"),
                Arguments.of(listOf("-e", "wall,interval=10ms"), "wall"),
                Arguments.of(listOf("-e", "itimer"), "itimer"),
                Arguments.of(listOf("--event=cycles"), "cycles"),
                Arguments.of(listOf("-e", "cpu", "--alloc", "512k"), "cpu"),
                // async-profiler records CPU by default only when nothing else is recorded.
                Arguments.of(listOf("--alloc", "512k"), "alloc"),
                Arguments.of(listOf("--lock", "10ms"), "lock"),
                Arguments.of(listOf("--nativemem", "1m"), "nativemem"),
                Arguments.of(listOf("alloc=512k"), "alloc"),
                Arguments.of(listOf("lock=10ms,alloc=1m"), "lock"),
                Arguments.of(listOf("--alloc", "512k", "-e", "itimer"), "itimer"),
                Arguments.of(listOf("--lock", "10ms", "cpu"), "cpu"),
                Arguments.of(listOf("-e", "alloc"), "alloc"),
                Arguments.of(ProfilingConstants.DEFAULT_ASPROF_ARGS, "cpu"),
                Arguments.of(listOf("-e", "java.lang.Thread.sleep"), "java.lang.Thread.sleep"),
                Arguments.of(listOf("-e", "cache-misses:u"), "cache_misses_u"),
                Arguments.of(listOf("-e", "a-b c}"), "a_b_c_"),
                // An empty event is no event, so the label never comes out empty and the chunk name never ends in `-e_`.
                Arguments.of(listOf("-e", ""), "cpu"),
                Arguments.of(listOf("event="), "cpu"),
                Arguments.of(listOf("-e", "%%"), "__"),
            )
    }
}
