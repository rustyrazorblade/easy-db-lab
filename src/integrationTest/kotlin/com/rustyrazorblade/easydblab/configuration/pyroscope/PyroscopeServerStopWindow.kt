package com.rustyrazorblade.easydblab.configuration.pyroscope

import java.time.Instant

private const val SERVER_SIGTERM = "received SIGINT/SIGTERM"
private const val SERVER_PORT_CLOSED = "msg=\"server stopped\""

/** The line Pyroscope 2.3.1 logs as the last step of a clean stop, from the same code that flushes its log. */
private const val PROCESS_STOPPED = "msg=\"Pyroscope stopped\""

/** What each 2.3.1 module logs as it stops; the modules stop and log well before the final batch. */
private const val MODULE_STOPPED = "msg=\"module stopped\""

/** The image whose shutdown this rule was read from; [PyroscopeServerStopWindowTest] fails when the cluster's image moves. */
internal const val STOP_WINDOW_IMAGE = "grafana/pyroscope:2.3.1"
private val SERVER_STAMP = Regex("ts=(\\S+)")
private const val CLEAN_EXIT = 0L

/** At most this many lines from the SIGTERM line on go into a failure message, so a long stop cannot flood it. */
private const val STOP_LINES_SHOWN = 300

/**
 * The window in which a stopping Pyroscope server refuses pushes: from the SIGTERM line in its [log]
 * to its port closing, as the pair (SIGTERM, port closed).
 *
 * The port closes at the `server stopped` line when the log has one. In Pyroscope 2.3.1 the log can
 * lose its last lines on a clean stop. The server writes its log through a buffer that a background
 * loop flushes every 100ms, and only the service manager's `stopped` listener drains it, after it
 * logs `Pyroscope stopped`. dskit runs that listener on its own goroutine, after the manager is
 * marked stopped. So `Run` can return, and the process exit with [CLEAN_EXIT], before the listener
 * runs, and the final batch is lost. That batch always holds `server stopped`, because the server
 * stops last, after every module it waits for (the compaction worker waits up to its 5s poll
 * interval), and `Pyroscope stopped`. The port is closed when the process exits, so [finishedAt]
 * ends the window then.
 *
 * Only a stop that matches that path ends at [finishedAt]. [exitCode] must be [CLEAN_EXIT], which in
 * 2.3.1 means the server stopped and logged its line. The log must show the modules stopping
 * (`module stopped` after SIGTERM), and it must have no `Pyroscope stopped` either. A log that has
 * `Pyroscope stopped` but no `server stopped` line means a message changed. A stop that was killed
 * or failed ended some other way. Both fail, with the exit code and every line after the SIGTERM
 * line, so the window is never widened for a stop nobody has explained. The rule holds for
 * [STOP_WINDOW_IMAGE] only. A test fails when the cluster's image moves, so the rule is read again
 * for the new version.
 */
internal fun serverStopWindow(
    log: String,
    finishedAt: Instant,
    exitCode: Long,
): Pair<Instant, Instant> {
    fun stampOf(line: String): Instant = Instant.parse(checkNotNull(SERVER_STAMP.find(line)) { "no ts= in: $line" }.groupValues[1])

    val lines = log.lines()
    val sigtermIndex = lines.indexOfFirst { SERVER_SIGTERM in it }
    check(sigtermIndex >= 0) { "no \"$SERVER_SIGTERM\" in the server log" }
    // Only what the server logged after SIGTERM explains how it stopped.
    val afterSigterm = lines.drop(sigtermIndex)
    val lostFinalBatch =
        exitCode == CLEAN_EXIT && afterSigterm.any { MODULE_STOPPED in it } && afterSigterm.none { PROCESS_STOPPED in it }
    val portClosed =
        afterSigterm.firstOrNull { SERVER_PORT_CLOSED in it }?.let(::stampOf)
            ?: finishedAt.takeIf { lostFinalBatch }
            ?: error(
                "no \"$SERVER_PORT_CLOSED\" after SIGTERM in the server log, and the stop is not a clean exit that lost " +
                    "its last log lines (exit code $exitCode, want $CLEAN_EXIT, a \"$MODULE_STOPPED\" line, and no " +
                    "\"$PROCESS_STOPPED\"; read for $STOP_WINDOW_IMAGE); the process " +
                    "exited at $finishedAt. The log from SIGTERM on:\n${stopLines(afterSigterm)}",
            )
    return stampOf(lines[sigtermIndex]) to portClosed
}

/** [afterSigterm] for a failure message: every line, or the first [STOP_LINES_SHOWN] and a count of the rest. */
private fun stopLines(afterSigterm: List<String>): String {
    val shown = afterSigterm.take(STOP_LINES_SHOWN).joinToString("\n")
    val rest = afterSigterm.size - STOP_LINES_SHOWN
    return if (rest > 0) "$shown\n... $rest more lines" else shown
}
