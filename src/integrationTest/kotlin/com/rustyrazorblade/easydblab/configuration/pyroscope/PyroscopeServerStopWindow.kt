package com.rustyrazorblade.easydblab.configuration.pyroscope

import java.time.Instant

private const val SERVER_SIGTERM = "received SIGINT/SIGTERM"
private const val SERVER_PORT_CLOSED = "msg=\"server stopped\""
private val SERVER_STAMP = Regex("ts=(\\S+)")

/** What the compaction worker logs while it retries a stopped metastore at shutdown (Pyroscope 2.3.1). */
private val COMPACTION_RETRY = listOf("failed to poll compaction jobs", "raft is already shutdown")
private const val LOG_TAIL_LINES = 40

/**
 * The window in which a stopping Pyroscope server refuses pushes: from the SIGTERM line in its [log]
 * to its port closing, as the pair (SIGTERM, port closed).
 *
 * The port closes at the `server stopped` line when the server logs one. It does not always: when a
 * compaction job is running at SIGTERM, the compaction worker retries against the already stopped
 * metastore for about ten seconds, and the process then exits with code 0 and no `server stopped`
 * line, while the HTTP server stays up and answers 422 the whole time. The port is closed at the
 * latest when the process exits, so [finishedAt] ends the window when the log has no such line, but
 * only when the log shows that retry ([COMPACTION_RETRY]) after the SIGTERM line. A log with neither line is a message that
 * changed or a different failure, so it fails with the log tail instead of weakening the check.
 */
internal fun serverStopWindow(
    log: String,
    finishedAt: Instant,
): Pair<Instant, Instant> {
    fun stampOf(line: String): Instant = Instant.parse(checkNotNull(SERVER_STAMP.find(line)) { "no ts= in: $line" }.groupValues[1])

    val lines = log.lines()
    val sigtermIndex = lines.indexOfFirst { SERVER_SIGTERM in it }
    check(sigtermIndex >= 0) { "no \"$SERVER_SIGTERM\" in the server log" }
    // Only what the server logged after SIGTERM explains how it stopped.
    val afterSigterm = lines.drop(sigtermIndex)
    val portClosed =
        afterSigterm.firstOrNull { SERVER_PORT_CLOSED in it }?.let(::stampOf)
            ?: finishedAt.takeIf { afterSigterm.any { line -> COMPACTION_RETRY.any { signature -> signature in line } } }
            ?: error(
                "no \"$SERVER_PORT_CLOSED\" after SIGTERM in the server log, and none of $COMPACTION_RETRY after it that explain " +
                    "its absence; log tail:\n${lines.takeLast(LOG_TAIL_LINES).joinToString("\n")}",
            )
    return stampOf(lines[sigtermIndex]) to portClosed
}
