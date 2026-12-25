package com.rustyrazorblade.easydblab.profiling

/**
 * Finds an async-profiler argument set that records wall-clock samples together with any other
 * sample that Pyroscope's JFR parser weights from the same buffer.
 *
 * The defect is described on [AsprofArgValidator]: `grafana/jfr-parser` v0.18.0 keeps one `values`
 * buffer for a whole upload, and a wall-clock sample leaves its batch count in `values[0]`. Every
 * later sample of another type that reads `values[0]` takes that count as its weight:
 * `jdk.ExecutionSample` (CPU), the allocation events, `jdk.JavaMonitorEnter`, `jdk.ThreadPark`,
 * `profiler.LiveObject` and `profiler.Malloc`. So wall-clock sampling must be the only recording in
 * its session. Only the arguments that start one of those recordings matter here; the rest of
 * async-profiler's surface passes through untouched.
 *
 * What starts a recording, from async-profiler 4.5's `arguments.cpp` and `profiler.cpp`:
 * - `event=wall` and `wall[=interval]` record wall-clock samples. `all` records them too, with CPU,
 *   allocation and lock samples, so it conflicts on its own.
 * - `event=alloc`, `event=lock` and `event=nativemem` only turn on those engines. Any other event
 *   name (`cpu`, `itimer`, `ctimer`, a perf event such as `cycles`, a Java method) selects the
 *   engine that writes `jdk.ExecutionSample`. `event=nativelock` writes an event the parser ignores.
 * - `cpu` sets the event to `cpu`; `alloc`, `lock` and `nativemem` turn their engines on;
 *   `jfrsync` adds the JDK's own JFR events, which include `jdk.ExecutionSample`.
 * - With no event, async-profiler defaults to `cpu` only when nothing else is recorded, so a bare
 *   `--wall 10ms` is a wall-only session.
 */
internal class WallClockExclusivity {
    /** One argument, as the user wrote it, and what it makes the session record. */
    private data class Recording(
        val argument: String,
        val records: String,
    )

    /** The wall-clock recording of a session and the first other recording beside it. */
    data class Conflict(
        val wallArgument: String,
        val otherArgument: String,
        val otherRecords: String,
    )

    /** @return the first conflict in [args], or null if wall-clock sampling is alone or absent. */
    fun find(args: List<String>): Conflict? {
        val recordings = recordings(args)
        recordings.firstOrNull { it.records == ALL_RECORDS }?.let { all ->
            return Conflict(all.argument, all.argument, ALL_RECORDS)
        }
        val wall = recordings.firstOrNull { it.records == WALL } ?: return null
        val other = recordings.firstOrNull { it.records != WALL } ?: return null
        return Conflict(wall.argument, other.argument, other.records)
    }

    private fun recordings(args: List<String>): List<Recording> {
        val found = mutableListOf<Recording>()
        var i = 0
        while (i < args.size) {
            val arg = args[i]
            val flag = arg.substringBefore('=')
            val inlineValue = if (arg.startsWith("-") && arg.contains('=')) arg.substringAfter('=') else null
            when {
                flag in VALUE_FLAGS && inlineValue == null && i + 1 < args.size -> {
                    found += flagRecordings(flag, args[i + 1], "$arg ${args[i + 1]}")
                    i++
                }
                flag in VALUE_FLAGS && inlineValue != null -> found += flagRecordings(flag, inlineValue, arg)
                arg == "--all" -> found += Recording(arg, ALL_RECORDS)
                !arg.startsWith("-") -> found += agentRecordings(arg, flagPosition = i == 0 || !args[i - 1].startsWith("-"))
            }
            i++
        }
        return found
    }

    private fun flagRecordings(
        flag: String,
        value: String,
        argument: String,
    ): List<Recording> =
        when (flag) {
            in EVENT_FLAGS -> {
                val event = value.substringBefore(',')
                val rest = value.substringAfter(',', "")
                listOfNotNull(eventRecording(event, argument)) +
                    if (rest.isEmpty()) emptyList() else agentRecordings(rest, flagPosition = true)
            }
            "--wall" -> listOf(Recording(argument, WALL))
            "--alloc" -> listOf(Recording(argument, ALLOC_RECORDS))
            "--lock" -> listOf(Recording(argument, LOCK_RECORDS))
            "--nativemem" -> listOf(Recording(argument, NATIVEMEM_RECORDS))
            "--jfrsync" -> listOf(Recording(argument, JFRSYNC_RECORDS))
            else -> emptyList()
        }

    private fun agentRecordings(
        value: String,
        flagPosition: Boolean,
    ): List<Recording> {
        // A token after a flag is that flag's value up to its first comma: asprof writes it as
        // `,flag=value`, so only the fragments after the comma reach the agent as options of their own.
        val fragments = value.split(",").let { if (flagPosition) it else it.drop(1) }
        return fragments.flatMap { fragment -> agentRecording(fragment) }
    }

    private fun agentRecording(fragment: String): List<Recording> =
        when (fragment.substringBefore('=')) {
            "event" -> listOfNotNull(eventRecording(fragment.substringAfter('='), fragment))
            "wall" -> listOf(Recording(fragment, WALL))
            "all" -> listOf(Recording(fragment, ALL_RECORDS))
            "cpu" -> listOf(Recording(fragment, CPU_RECORDS))
            "alloc" -> listOf(Recording(fragment, ALLOC_RECORDS))
            "lock" -> listOf(Recording(fragment, LOCK_RECORDS))
            "nativemem" -> listOf(Recording(fragment, NATIVEMEM_RECORDS))
            "jfrsync" -> listOf(Recording(fragment, JFRSYNC_RECORDS))
            else -> emptyList()
        }

    private fun eventRecording(
        event: String,
        argument: String,
    ): Recording? =
        when (event) {
            "wall" -> Recording(argument, WALL)
            "alloc" -> Recording(argument, ALLOC_RECORDS)
            "lock" -> Recording(argument, LOCK_RECORDS)
            "nativemem" -> Recording(argument, NATIVEMEM_RECORDS)
            "nativelock", "" -> null
            else -> Recording(argument, CPU_RECORDS)
        }

    private companion object {
        const val WALL = "wall-clock samples"
        const val CPU_RECORDS = "CPU samples (jdk.ExecutionSample)"
        const val ALLOC_RECORDS = "allocation samples"
        const val LOCK_RECORDS = "lock samples"
        const val NATIVEMEM_RECORDS = "native memory samples"
        const val JFRSYNC_RECORDS = "the JDK's own JFR events, including jdk.ExecutionSample"
        const val ALL_RECORDS = "CPU, allocation and lock samples"
        val EVENT_FLAGS = setOf("-e", "--event")
        val VALUE_FLAGS = EVENT_FLAGS + setOf("--wall", "--alloc", "--lock", "--nativemem", "--jfrsync")
    }
}
