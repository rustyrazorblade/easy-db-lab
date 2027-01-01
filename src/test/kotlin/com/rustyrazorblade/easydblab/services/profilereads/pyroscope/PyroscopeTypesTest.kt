package com.rustyrazorblade.easydblab.services.profilereads.pyroscope

import com.rustyrazorblade.easydblab.services.ProfileKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/** Which Pyroscope type IDs each [ProfileKind] reads, and which IDs no kind reads. */
class PyroscopeTypesTest {
    @ParameterizedTest
    @MethodSource("kindIds")
    fun `each kind reads exactly the IDs its senders write`(
        kind: ProfileKind,
        ids: List<String>,
    ) {
        assertThat(PyroscopeTypes.idsOf(kind)).containsExactlyElementsOf(ids)
    }

    @ParameterizedTest
    @EnumSource(ProfileKind::class)
    fun `every ID a kind reads maps back to that kind`(kind: ProfileKind) {
        assertThat(PyroscopeTypes.idsOf(kind)).isNotEmpty().allSatisfy { assertThat(PyroscopeTypes.kindOf(it)).isEqualTo(kind) }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "memory:alloc_in_new_tlab_objects:count:space:bytes",
            "memory:alloc_outside_tlab_objects:count:space:bytes",
            "mutex:contentions:count:mutex:count",
            "block:contentions:count:block:count",
            "wall:wall:nanoseconds:cpu:nanoseconds",
            "goroutine:goroutine:count:goroutine:count",
            "",
        ],
    )
    fun `a count sibling or an unknown ID maps to no kind`(typeId: String) {
        assertThat(PyroscopeTypes.kindOf(typeId)).isNull()
    }

    companion object {
        @JvmStatic
        fun kindIds(): List<Arguments> =
            listOf(
                Arguments.of(ProfileKind.CPU, listOf("process_cpu:cpu:nanoseconds:cpu:nanoseconds")),
                Arguments.of(
                    ProfileKind.ALLOC,
                    listOf("memory:alloc_in_new_tlab_bytes:bytes:space:bytes", "memory:alloc_outside_tlab_bytes:bytes:space:bytes"),
                ),
                Arguments.of(ProfileKind.LOCK, listOf("mutex:delay:nanoseconds:mutex:count", "block:delay:nanoseconds:block:count")),
                Arguments.of(ProfileKind.WALL, listOf("wall:wall:nanoseconds:wall:nanoseconds")),
            )
    }
}
