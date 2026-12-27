package com.rustyrazorblade.easydblab.services.profilereads.pyroscope

import com.rustyrazorblade.easydblab.services.ProfileKind

/**
 * Which Pyroscope profile type IDs (`name:sample_type:sample_unit:period_type:period_unit`) each
 * [ProfileKind] reads. The IDs are the ones jfr-parser v0.18.0 (pinned by Pyroscope 2.3.1) writes
 * for the Java agent and `cassandra profile start`; eBPF writes the CPU ID only. async-profiler
 * writes the outside-TLAB ID only through its TLAB hooks (JDK 8); on JDK 11 and newer it samples
 * through JVMTI and records every allocation, a large one too, as in a new TLAB.
 *
 * One kind is one unit, so the values of its IDs add up: allocation inside and outside TLABs are
 * both bytes, monitor and thread-park delay are both nanoseconds. The count siblings
 * (`alloc_in_new_tlab_objects`, `contentions`) are a second measure of the same events, so no kind
 * maps them; they and every other ID still reach the port as the series' native type.
 */
object PyroscopeTypes {
    /** CPU time, from async-profiler and eBPF. */
    const val CPU = "process_cpu:cpu:nanoseconds:cpu:nanoseconds"

    /** Wall-clock time. */
    const val WALL = "wall:wall:nanoseconds:wall:nanoseconds"

    /** Bytes allocated in a new TLAB. */
    const val ALLOC_IN_NEW_TLAB = "memory:alloc_in_new_tlab_bytes:bytes:space:bytes"

    /** Bytes allocated outside any TLAB (large objects). */
    const val ALLOC_OUTSIDE_TLAB = "memory:alloc_outside_tlab_bytes:bytes:space:bytes"

    /** Time blocked entering a monitor. */
    const val MONITOR_DELAY = "mutex:delay:nanoseconds:mutex:count"

    /** Time parked on a `java.util.concurrent` lock. */
    const val PARK_DELAY = "block:delay:nanoseconds:block:count"

    private val IDS: Map<ProfileKind, List<String>> =
        mapOf(
            ProfileKind.CPU to listOf(CPU),
            ProfileKind.ALLOC to listOf(ALLOC_IN_NEW_TLAB, ALLOC_OUTSIDE_TLAB),
            ProfileKind.LOCK to listOf(MONITOR_DELAY, PARK_DELAY),
            ProfileKind.WALL to listOf(WALL),
        )

    private val KINDS: Map<String, ProfileKind> = IDS.flatMap { (kind, ids) -> ids.map { it to kind } }.toMap()

    /** Every type ID [kind] reads, in a fixed order. */
    fun idsOf(kind: ProfileKind): List<String> = IDS.getValue(kind)

    /** The kind [typeId] maps to, or null for an ID no kind reads. */
    fun kindOf(typeId: String): ProfileKind? = KINDS[typeId]
}
