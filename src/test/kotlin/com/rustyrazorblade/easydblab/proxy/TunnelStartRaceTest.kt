package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Concurrent easy-db-lab commands in one workspace asking for the SOCKS tunnel (issue #1367), each in
 * its own JVM ([TunnelStartRaceMain]): under the workspace's tunnel lock exactly one tunnel is
 * launched and every other command reuses it, with no lock (the control) several are launched, and a
 * command that waits past its bound fails with a message that names the lock.
 */
internal class TunnelStartRaceTest {
    @TempDir
    lateinit var workspace: File

    @BeforeEach
    fun writeSshConfig() {
        File(workspace, Constants.Workspace.SSH_CONFIG_FILE).writeText("Host control0\n  Hostname 10.0.1.5\n")
    }

    @Test
    fun `under the tunnel lock, racing commands launch one tunnel and the rest reuse it`() {
        val results = race(TunnelStartRaceMain.LOCK_FILE)

        val launches = launches()
        assertThat(launches).withFailMessage("launched: %s, results: %s", launches, results).hasSize(1)
        val launchedPort = launches.single().second
        assertThat(results.map { it.port }).containsOnly(launchedPort)
        assertThat(results.count { it.reused }).isEqualTo(RACERS - 1)
    }

    @Test
    fun `control - with no lock, racing commands each launch their own tunnel`() {
        val results = race(TunnelStartRaceMain.LOCK_NONE)

        assertThat(launches()).withFailMessage("the race did not happen: %s", results).hasSizeGreaterThan(1)
    }

    @Test
    fun `a command that waits past its bound for another's start fails and names the lock`() {
        val holder = racer(id = 0, lock = TunnelStartRaceMain.LOCK_FILE, waitMs = LONG_WAIT_MS, holdMs = HOLDER_HOLD_MS)
        File(workspace, TunnelStartRaceMain.GO_FILE).createNewFile()
        // The holder appends its launch inside the lock, before it holds.
        pollUntilOrThrow("the holder's launch", LIMIT, POLL, done = { it }) { launches().isNotEmpty() }

        val waiter = racer(id = 1, lock = TunnelStartRaceMain.LOCK_FILE, waitMs = SHORT_WAIT_MS, holdMs = 0)
        val waited = finish(waiter)

        assertThat(waited.exitCode).withFailMessage(waited.output).isEqualTo(TunnelStartRaceMain.FAILED)
        assertThat(waited.output)
            .contains("starting or stopping the SOCKS5 tunnel")
            .contains(File(workspace, Constants.Proxy.TUNNEL_LOCK_FILE).absolutePath)
        assertThat(finish(holder).exitCode).isZero()
    }

    /** What one racer printed and its exit status. */
    private data class Finished(
        val exitCode: Int,
        val output: String,
    )

    /** One racer's tunnel: its [port] and whether it reused one another racer recorded. */
    private data class Obtained(
        val port: Int,
        val reused: Boolean,
    )

    /** Starts [RACERS] racers under [lock], releases them together, and returns what each obtained. */
    private fun race(lock: String): List<Obtained> {
        val racers = (0 until RACERS).map { racer(it, lock, LONG_WAIT_MS, RACE_HOLD_MS) }
        pollUntilOrThrow("every racer to be ready", LIMIT, POLL, done = { it }) {
            (0 until RACERS).all { File(workspace, "ready-$it").exists() }
        }
        File(workspace, TunnelStartRaceMain.GO_FILE).createNewFile()
        return racers.map { process ->
            val finished = finish(process)
            assertThat(finished.exitCode).withFailMessage(finished.output).isZero()
            val (port, reused) =
                finished.output
                    .lines()
                    .single { it.startsWith(TunnelStartRaceMain.RESULT) }
                    .split(' ')
                    .drop(1)
            Obtained(port.toInt(), reused.toBooleanStrict())
        }
    }

    private fun racer(
        id: Int,
        lock: String,
        waitMs: Long,
        holdMs: Long,
    ): Process =
        ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").absolutePath,
            "-cp",
            System.getProperty("java.class.path"),
            TunnelStartRaceMain::class.java.name,
            workspace.absolutePath,
            "$id",
            "${PORT_BASE + id}",
            lock,
            "$waitMs",
            "$holdMs",
        ).redirectErrorStream(true).start()

    private fun finish(process: Process): Finished {
        val output = process.inputStream.bufferedReader().readText()
        assertThat(process.waitFor(LIMIT.seconds, TimeUnit.SECONDS)).withFailMessage("a racer did not exit: %s", output).isTrue()
        return Finished(process.exitValue(), output)
    }

    /** Every launch the racers recorded, as (PID, port). */
    private fun launches(): List<Pair<Long, Int>> =
        File(workspace, TunnelStartRaceMain.LAUNCHES_FILE)
            .takeIf { it.isFile }
            ?.readLines()
            ?.filter { it.isNotBlank() }
            ?.map { line -> line.split(' ').let { (pid, port) -> pid.toLong() to port.toInt() } }
            ?: emptyList()

    private companion object {
        const val RACERS = 3
        const val PORT_BASE = 21000
        const val LONG_WAIT_MS = 60_000L
        const val SHORT_WAIT_MS = 500L

        /** Long enough that every racer reaches the state file while the first one is still launching. */
        const val RACE_HOLD_MS = 1_500L

        /** Long past [SHORT_WAIT_MS], so the waiter's bound ends while the holder still holds. */
        const val HOLDER_HOLD_MS = 5_000L
        val LIMIT: Duration = Duration.ofSeconds(60)
        val POLL: Duration = Duration.ofMillis(20)
    }
}
