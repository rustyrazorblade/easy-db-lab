package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

/** How `--type` and `--profiler` text becomes a [ProfileKind] and a [Profiler]. */
class ProfileKindTest {
    @ParameterizedTest
    @EnumSource(ProfileKind::class)
    fun `every kind parses from its short name in any case`(kind: ProfileKind) {
        assertThat(ProfileKind.parse(kind.shortName)).isEqualTo(kind)
        assertThat(ProfileKind.parse(kind.shortName.uppercase())).isEqualTo(kind)
    }

    @ParameterizedTest
    @ValueSource(strings = ["heap", "", "cpu ", "process_cpu"])
    fun `an unknown type fails listing every short name in order`(text: String) {
        assertThatThrownBy { ProfileKind.parse(text) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("'$text'")
            .hasMessageContaining("cpu, alloc, lock, wall")
    }

    @Test
    fun `the short names are the four the commands document`() {
        assertThat(ProfileKind.entries.map { it.shortName }).containsExactly("cpu", "alloc", "lock", "wall")
    }

    @ParameterizedTest
    @ValueSource(strings = ["ebpf", "asprof", "ASPROF"])
    fun `a profiler option is ebpf or asprof`(text: String) {
        assertThat(Profiler.parseOption(text).label).isEqualTo(text.lowercase())
    }

    @ParameterizedTest
    @ValueSource(strings = ["pyroscope", "jfr", ""])
    fun `any other profiler option fails listing both`(text: String) {
        assertThatThrownBy { Profiler.parseOption(text) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("asprof, ebpf")
    }
}
