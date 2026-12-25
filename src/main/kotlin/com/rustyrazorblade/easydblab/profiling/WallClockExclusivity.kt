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
 *
 * A CLI flag's value is the next token, whatever it is, as in `asprof`'s `main.cpp` (`args.next()`):
 * `--wall --alloc 2m` hands `--alloc` to `--wall` as its interval, so no allocation recording starts.
 */
internal class WallClockExclusivity {
    /**
     * What an argument makes the session record; [description] is the wording of a rejection,
     * [event] the event a session of only this recording is labelled with, and [recordsCpu] whether
     * it writes `jdk.ExecutionSample`.
     */
    enum class Sample(
        val description: String,
        val event: String,
        val recordsCpu: Boolean,
    ) {
        WALL("wall-clock samples", ProfilingConstants.WALL_EVENT, false),
        CPU("CPU samples (jdk.ExecutionSample)", ProfilingConstants.DEFAULT_EVENT, true),
        ALLOC("allocation samples", "alloc", false),
        LOCK("lock samples", "lock", false),
        NATIVEMEM("native memory samples", "nativemem", false),
        JFRSYNC("the JDK's own JFR events, including jdk.ExecutionSample", ProfilingConstants.DEFAULT_EVENT, true),
        ALL("CPU, allocation and lock samples", ProfilingConstants.DEFAULT_EVENT, true),
    }

    /**
     * One argument, as the user wrote it, and what it makes the session record. [event] is the
     * event name the user gave (`-e itimer`), or the sample's own.
     */
    private data class Recording(
        val argument: String,
        val sample: Sample,
        val event: String = sample.event,
    )

    /** The wall-clock recording of a session and the first other recording beside it. */
    data class Conflict(
        val wallArgument: String,
        val otherArgument: String,
        val other: Sample,
    )

    /** @return the first conflict in [args], or null if wall-clock sampling is alone or absent. */
    fun find(args: List<String>): Conflict? {
        val recordings = recordings(args)
        recordings.firstOrNull { it.sample == Sample.ALL }?.let { all ->
            return Conflict(all.argument, all.argument, Sample.ALL)
        }
        val wall = recordings.firstOrNull { it.sample == Sample.WALL } ?: return null
        val other = recordings.firstOrNull { it.sample != Sample.WALL } ?: return null
        return Conflict(wall.argument, other.argument, other.sample)
    }

    /**
     * The event this session's uploads are labelled with, unsanitised (see [asprofEventLabel]):
     * - `wall` when it records wall-clock samples in any spelling this class recognises;
     * - else the event of its first CPU recording (`itimer` for `-e itimer`, `cpu` for `cpu` or
     *   `jfrsync`);
     * - else the event of its first recording: `--alloc 512k` alone is `alloc`, because
     *   async-profiler 4.x records CPU by default only when nothing else is recorded
     *   (`arguments.cpp`: `_event == NULL && _alloc < 0 && _lock < 0 && _wall < 0 && _nativemem < 0`);
     * - else `cpu`, that default.
     *
     * `wall` wins over any other recording only because `start` already refuses wall beside another
     * recording (this class's check), so the two rules must change together. Callers use
     * [asprofEventLabel], which sanitises the result.
     */
    fun eventName(args: List<String>): String {
        val recordings = recordings(args)
        val cpu = recordings.firstOrNull { it.sample.recordsCpu }
        return when {
            recordings.any { it.sample == Sample.WALL } -> ProfilingConstants.WALL_EVENT
            cpu != null -> cpu.event
            else -> recordings.firstOrNull()?.event ?: ProfilingConstants.DEFAULT_EVENT
        }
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
                // The node appends `-o jfr ...` after the user's arguments, so a trailing flag takes
                // `-o` as its value and its recording still starts.
                flag in FLAG_SAMPLES && inlineValue == null -> found += flagRecordings(flag, "", arg)
                arg == "--all" -> found += Recording(arg, Sample.ALL)
                !arg.startsWith("-") -> found += agentRecordings(arg, flagPosition = inFlagPosition(args, i))
            }
            i++
        }
        return found
    }

    private fun inFlagPosition(
        args: List<String>,
        index: Int,
    ): Boolean = index == 0 || !args[index - 1].startsWith("-")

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
            else -> listOfNotNull(FLAG_SAMPLES[flag]?.let { Recording(argument, it) })
        }

    private fun agentRecordings(
        value: String,
        flagPosition: Boolean,
    ): List<Recording> {
        // A token after a flag is that flag's value up to its first comma: asprof writes it as
        // `,flag=value`, so only the fragments after the comma reach the agent as options of their own.
        val fragments = value.split(",").let { if (flagPosition) it else it.drop(1) }
        return fragments.mapNotNull { fragment -> agentRecording(fragment) }
    }

    private fun agentRecording(fragment: String): Recording? {
        val key = fragment.substringBefore('=')
        return if (key == "event") {
            eventRecording(fragment.substringAfter('='), fragment)
        } else {
            AGENT_SAMPLES[key]?.let { Recording(fragment, it) }
        }
    }

    private fun eventRecording(
        event: String,
        argument: String,
    ): Recording? =
        when (event) {
            "nativelock", "" -> null
            else -> Recording(argument, EVENT_SAMPLES[event] ?: Sample.CPU, event)
        }

    private companion object {
        val EVENT_FLAGS = setOf("-e", "--event")

        /**
         * Event names that do not select a CPU engine; every other name does, so a misspelt name
         * (`-e wal`) counts as CPU and its message says so.
         */
        val EVENT_SAMPLES =
            mapOf(
                ProfilingConstants.WALL_EVENT to Sample.WALL,
                "alloc" to Sample.ALLOC,
                "lock" to Sample.LOCK,
                "nativemem" to Sample.NATIVEMEM,
            )

        /** CLI flags that take a value and start a recording. */
        val FLAG_SAMPLES =
            mapOf(
                "--wall" to Sample.WALL,
                "--alloc" to Sample.ALLOC,
                "--lock" to Sample.LOCK,
                "--nativemem" to Sample.NATIVEMEM,
                "--jfrsync" to Sample.JFRSYNC,
            )
        val VALUE_FLAGS = EVENT_FLAGS + FLAG_SAMPLES.keys

        /** Agent-option keys that start a recording, other than `event`. */
        val AGENT_SAMPLES =
            mapOf(
                "wall" to Sample.WALL,
                "all" to Sample.ALL,
                "cpu" to Sample.CPU,
                "alloc" to Sample.ALLOC,
                "lock" to Sample.LOCK,
                "nativemem" to Sample.NATIVEMEM,
                "jfrsync" to Sample.JFRSYNC,
            )
    }
}
