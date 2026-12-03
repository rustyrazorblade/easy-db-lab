package com.rustyrazorblade.easydblab.configuration.pyroscope

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * [serverStopWindow] reads the window a stopping Pyroscope refuses pushes in. The log lines below
 * are the shapes Pyroscope 2.3.1 writes, including the shutdown a running compaction job holds open
 * for ten seconds, which ends with exit code 0 and no `server stopped` line.
 */
class PyroscopeServerStopWindowTest {
    private val sigterm =
        "ts=2026-12-03T01:17:34.429506413Z caller=signals.go:62 level=info msg=\"=== received SIGINT/SIGTERM ===\\n*** exiting\""
    private val moduleStopped =
        "ts=2026-12-03T01:17:34.43240462Z caller=module_service.go:120 level=info msg=\"module stopped\" module=metastore"
    private val serverStopped = "ts=2026-12-03T01:17:35.100000000Z caller=server.go:1 level=info msg=\"server stopped\""
    private val exited = Instant.parse("2026-12-03T01:17:46.110403704Z")

    @Test
    fun `the port closes at the server stopped line when the server logs one`() {
        val window = serverStopWindow(listOf(sigterm, moduleStopped, serverStopped).joinToString("\n"), exited)

        assertThat(window.first).isEqualTo(Instant.parse("2026-12-03T01:17:34.429506413Z"))
        assertThat(window.second).isEqualTo(Instant.parse("2026-12-03T01:17:35.100000000Z"))
    }

    @Test
    fun `a shutdown that exits without a server stopped line ends at the process exit`() {
        val window = serverStopWindow(listOf(sigterm, moduleStopped).joinToString("\n"), exited)

        assertThat(window.first).isEqualTo(Instant.parse("2026-12-03T01:17:34.429506413Z"))
        assertThat(window.second).isEqualTo(exited)
    }

    @Test
    fun `a log with no SIGTERM line is not a stop and fails`() {
        assertThatThrownBy { serverStopWindow(moduleStopped, exited) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("received SIGINT/SIGTERM")
    }
}
