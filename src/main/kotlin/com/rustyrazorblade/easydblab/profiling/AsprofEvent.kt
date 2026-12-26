package com.rustyrazorblade.easydblab.profiling

/** The characters an event may not carry into a Pyroscope label value or a chunk file name. */
private val UNSAFE_LABEL_CHARS = Regex("[^A-Za-z0-9_.]")

/**
 * The async-profiler event a profiling session records, as a value safe for a Pyroscope label and
 * for a file name.
 *
 * Pyroscope's JFR parser turns the RUNNABLE samples of a wall-clock upload into `process_cpu`, so a
 * reader cannot tell a wall-only session's profile from a CPU one without being told. Every upload
 * carries `asprof_event=<this value>`, so a reader can exclude `asprof_event="wall"`.
 *
 * The event is chosen by [WallClockExclusivity.eventName]. Every character outside `[A-Za-z0-9_.]`
 * becomes `_`, so the value cannot break a label set or a chunk file name.
 */
fun asprofEventLabel(args: List<String>): String = WallClockExclusivity().eventName(args).replace(UNSAFE_LABEL_CHARS, "_")
