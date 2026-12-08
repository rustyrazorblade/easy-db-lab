package com.rustyrazorblade.easydblab.configuration.pyroscope

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * [serverStopWindow] reads the window a stopping Pyroscope refuses pushes in. The log lines below
 * are the shapes Pyroscope 2.3.1 writes: a clean stop that logs its last lines, and a clean stop
 * whose last batch of lines is lost because the process exits before its log buffer is drained,
 * which leaves no `server stopped` and no `Pyroscope stopped` line.
 */
class PyroscopeServerStopWindowTest {
    private val sigterm =
        "ts=2026-12-03T01:17:34.429506413Z caller=signals.go:62 level=info msg=\"=== received SIGINT/SIGTERM ===\\n*** exiting\""
    private val waitingForJobs =
        "ts=2026-12-03T01:17:34.429541268Z caller=worker.go:209 level=info component=compaction-worker msg=\"waiting for all jobs to finish\""
    private val moduleStopped =
        "ts=2026-12-03T01:17:34.43240462Z caller=module_service.go:120 level=info msg=\"module stopped\" module=metastore"
    private val lastFlushed =
        "ts=2026-12-03T01:17:34.432488025Z caller=module_service.go:120 level=info msg=\"module stopped\" module=placement-manager"
    private val serverStopped = "ts=2026-12-03T01:17:35.100000000Z caller=modules.go:838 level=info msg=\"server stopped\""
    private val processStopped = "ts=2026-12-03T01:17:35.100050000Z caller=pyroscope.go:941 level=info msg=\"Pyroscope stopped\""
    private val compactionRetry =
        "ts=2026-12-03T01:17:41.839516979Z caller=worker.go:258 level=error component=compaction-worker " +
            "msg=\"failed to poll compaction jobs\" err=\"terminated after 50 retries\""
    private val exited = Instant.parse("2026-12-03T01:17:39.110403704Z")

    /** What CI saw: every module but the compaction worker stops, and the log ends before its poll tick. */
    private val lostFinalBatch = listOf(sigterm, waitingForJobs, moduleStopped, lastFlushed).joinToString("\n")

    @Test
    fun `the port closes at the server stopped line when the server logs one`() {
        val window = serverStopWindow(listOf(sigterm, moduleStopped, serverStopped, processStopped).joinToString("\n"), exited, 0)

        assertThat(window.first).isEqualTo(Instant.parse("2026-12-03T01:17:34.429506413Z"))
        assertThat(window.second).isEqualTo(Instant.parse("2026-12-03T01:17:35.100000000Z"))
    }

    @Test
    fun `a clean exit that lost its last log lines ends at the process exit`() {
        val window = serverStopWindow(lostFinalBatch, exited, 0)

        assertThat(window.first).isEqualTo(Instant.parse("2026-12-03T01:17:34.429506413Z"))
        assertThat(window.second).isEqualTo(exited)
    }

    @Test
    fun `a killed stop with the same log is not that path and fails, naming the exit code and the log from SIGTERM on`() {
        assertThatThrownBy { serverStopWindow(lostFinalBatch, exited, 137) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("exit code 137")
            .hasMessageContaining(exited.toString())
            .hasMessageContaining(sigterm)
            .hasMessageContaining("waiting for all jobs to finish")
    }

    @Test
    fun `a stop that failed is not that path either`() {
        assertThatThrownBy { serverStopWindow(lostFinalBatch, exited, 1) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("exit code 1,")
    }

    @Test
    fun `a log with Pyroscope stopped but no server stopped line means a message changed, and fails`() {
        assertThatThrownBy { serverStopWindow(listOf(sigterm, moduleStopped, processStopped).joinToString("\n"), exited, 0) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Pyroscope stopped")
            .hasMessageContaining("server stopped")
    }

    @Test
    fun `a clean exit after the compaction worker retried the stopped metastore is the same path`() {
        val window = serverStopWindow(listOf(sigterm, moduleStopped, compactionRetry).joinToString("\n"), exited, 0)

        assertThat(window.second).isEqualTo(exited)
    }

    @Test
    fun `a failure shows the lines right after SIGTERM, not only the end of a long stop`() {
        val after = (1..400).map { "ts=2026-12-03T01:17:35Z level=info msg=\"step $it\"" }

        assertThatThrownBy { serverStopWindow((listOf("before", sigterm) + after).joinToString("\n"), exited, 137) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(sigterm)
            .hasMessageContaining("msg=\"step 1\"\n")
            .hasMessageContaining("msg=\"step 299\"\n... 101 more lines")
            .hasMessageNotContaining("before")
            .hasMessageNotContaining("step 300\"")
    }

    @Test
    fun `a clean exit whose log shows no module stopping is not that path, and fails`() {
        assertThatThrownBy { serverStopWindow(listOf(sigterm, waitingForJobs).joinToString("\n"), exited, 0) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("module stopped")
    }

    @Test
    fun `the rule was read from the image the cluster runs`() {
        assertThat(PyroscopeManifestBuilder.SERVER_IMAGE)
            .describedAs("read serverStopWindow again against the new image's shutdown, then move STOP_WINDOW_IMAGE")
            .isEqualTo(STOP_WINDOW_IMAGE)
    }

    @Test
    fun `a log with no SIGTERM line is not a stop and fails`() {
        assertThatThrownBy { serverStopWindow(moduleStopped, exited, 0) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("received SIGINT/SIGTERM")
    }
}
