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
 * Concurrent easy-db-lab commands in one workspace asking for or stopping the SOCKS tunnel (issue
 * #1367), each in its own JVM ([TunnelStartRaceMain]): under the workspace's tunnel lock exactly one
 * tunnel is launched and every other command reuses it, with no lock (the control) several are
 * launched, a command that waits past its bound fails with a message that names the lock, a stop
 * waits for an in-flight start and then stops the tunnel it recorded, and a killed holder leaves
 * the lock free.
 *
 * No test depends on how fast a child JVM starts: a launch that must still be running when another
 * racer arrives waits for the test's release file, or for every racer to have launched.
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
        val results = race(TunnelStartRaceMain.LOCK_FILE, gate = "${TunnelStartRaceMain.GATE_HOLD}$RACE_HOLD_MS")

        val launches = launches()
        assertThat(launches).withFailMessage("launched: %s, results: %s", launches, results).hasSize(1)
        val launchedPort = launches.single().second
        assertThat(results.map { it.port }).containsOnly(launchedPort)
        assertThat(results.count { it.reused }).isEqualTo(RACERS - 1)
    }

    @Test
    fun `racing commands that find the tunnel up reuse it at the same time, without the lock`() {
        File(workspace, TunnelStartRaceMain.GO_FILE).createNewFile()
        val seeded = finish(racer(id = SEED_ID, lock = TunnelStartRaceMain.LOCK_FILE, waitMs = LONG_WAIT_MS))
        assertThat(seeded.output).withFailMessage(seeded.output).contains("${TunnelStartRaceMain.RESULT} ${PORT_BASE + SEED_ID} false")

        // Each probe passes only once every racer is probing, so reuses that wait on one another fail.
        val results =
            race(
                TunnelStartRaceMain.LOCK_FILE,
                gate = "${TunnelStartRaceMain.GATE_HOLD}0",
                "${TunnelStartRaceMain.PROBE_GATE_PROBES}$RACERS",
            )

        assertThat(launches()).withFailMessage("launched: %s, results: %s", launches(), results).hasSize(1)
        assertThat(results).containsOnly(Obtained(PORT_BASE + SEED_ID, reused = true, waited = false))
    }

    @Test
    fun `commands that waited for another's start verify the tunnel it recorded at the same time, outside the lock`() {
        // One racer launches and holds the lock; every other probe passes only once all the waiters probe.
        val results =
            race(
                TunnelStartRaceMain.LOCK_FILE,
                gate = "${TunnelStartRaceMain.GATE_HOLD}$RACE_HOLD_MS",
                "${TunnelStartRaceMain.PROBE_GATE_WAITERS}${RACERS - 1}",
            )

        val launches = launches()
        assertThat(launches).withFailMessage("launched: %s, results: %s", launches, results).hasSize(1)
        assertThat(results.map { it.port }).containsOnly(launches.single().second)
        assertThat(results.count { it.reused }).isEqualTo(RACERS - 1)
    }

    @Test
    fun `control - with no lock, racing commands each launch their own tunnel`() {
        // Each launch waits until every racer has launched, so none records a tunnel another could reuse.
        val results = race(TunnelStartRaceMain.LOCK_NONE, gate = "${TunnelStartRaceMain.GATE_LAUNCHES}$RACERS")

        assertThat(launches()).withFailMessage("the race did not happen: %s", results).hasSize(RACERS)
    }

    @Test
    fun `a command that waits past its bound for another's start fails and names the lock`() {
        val holder = startHolder()

        val waited = finish(racer(id = 1, lock = TunnelStartRaceMain.LOCK_FILE, waitMs = SHORT_WAIT_MS))

        assertThat(waited.exitCode).withFailMessage("%s", waited).isEqualTo(TunnelStartRaceMain.FAILED)
        assertThat(waited.output)
            .contains("starting or stopping the SOCKS5 tunnel")
            .contains(File(workspace, Constants.Proxy.TUNNEL_LOCK_FILE).absolutePath)
        // It said once, not on every poll, why it was quiet, and on stderr, so a `--json` stdout stays JSON.
        assertThat(waited.errors.lines().count { it == WorkspaceTunnelLock.WAIT_NOTICE }).withFailMessage(waited.errors).isEqualTo(1)
        assertThat(waited.output).doesNotContain(WorkspaceTunnelLock.WAIT_NOTICE)
        release()
        assertThat(finish(holder).exitCode).isZero()
    }

    @Test
    fun `a stop waits for an in-flight start, then stops the tunnel it recorded`() {
        val holder = startHolder()
        val holderPid = launches().single().first

        val stopper = racer(id = 1, lock = TunnelStartRaceMain.LOCK_FILE, waitMs = LONG_WAIT_MS, action = TunnelStartRaceMain.ACTION_STOP)
        pollUntilOrThrow("the stop to call the service", LIMIT, POLL, done = { it }) { File(workspace, "entering-1").exists() }
        // With no lock the stop would read no record and end here with NotRunning.
        assertThat(stopper.waitFor(STOP_SETTLE.toMillis(), TimeUnit.MILLISECONDS))
            .withFailMessage("the stop ended while the start held the lock")
            .isFalse()

        release()
        val started = finish(holder)
        val stopped = finish(stopper)

        assertThat(started.exitCode).withFailMessage("%s", started).isZero()
        assertThat(stopped.exitCode).withFailMessage("%s", stopped).isZero()
        assertThat(stopped.output).contains("${TunnelStartRaceMain.STOP} ${TunnelStopResult.Stopped(holderPid.toInt())}")
        assertThat(File(workspace, Constants.Vpc.SOCKS5_PROXY_STATE_FILE)).doesNotExist()
    }

    @Test
    fun `a holder killed inside its start leaves the lock free for the next command`() {
        val holder = startHolder()

        holder.destroyForcibly()
        assertThat(holder.waitFor(LIMIT.seconds, TimeUnit.SECONDS)).withFailMessage("the killed holder did not exit").isTrue()
        val next = finish(racer(id = 1, lock = TunnelStartRaceMain.LOCK_FILE, waitMs = AFTER_KILL_WAIT_MS))

        assertThat(next.exitCode).withFailMessage("%s", next).isZero()
        // The holder died before it recorded its tunnel, so the next command launched its own.
        assertThat(launches()).hasSize(2)
        assertThat(next.output).contains("${TunnelStartRaceMain.RESULT} ${PORT_BASE + 1} false")
    }

    /** What one racer printed on stdout ([output]) and on stderr ([errors]), and its exit status. */
    private data class Finished(
        val exitCode: Int,
        val output: String,
        val errors: String,
    )

    /** Where each racer's stderr goes, kept apart from its stdout. */
    private val errorFiles = mutableMapOf<Process, File>()

    /**
     * One racer's tunnel: its [port], whether it reused one another racer recorded, and whether it
     * [waited] for the tunnel lock (it printed [WorkspaceTunnelLock.WAIT_NOTICE]).
     */
    private data class Obtained(
        val port: Int,
        val reused: Boolean,
        val waited: Boolean,
    )

    /**
     * Starts racer 0 under the lock with a launch that waits for [release], and returns once it is
     * inside that launch, holding the lock.
     */
    private fun startHolder(): Process {
        val holder = racer(id = 0, lock = TunnelStartRaceMain.LOCK_FILE, waitMs = LONG_WAIT_MS, gate = TunnelStartRaceMain.GATE_RELEASE)
        File(workspace, TunnelStartRaceMain.GO_FILE).createNewFile()
        // The holder appends its launch inside the lock, then waits for the release file.
        pollUntilOrThrow("the holder's launch", LIMIT, POLL, done = { it }) { launches().isNotEmpty() }
        return holder
    }

    private fun release() {
        File(workspace, TunnelStartRaceMain.RELEASE_FILE).createNewFile()
    }

    /**
     * Starts [RACERS] racers under [lock], with the launch [gate] and the [probeGate], releases them
     * together, and returns what each obtained.
     */
    private fun race(
        lock: String,
        gate: String,
        probeGate: String = TunnelStartRaceMain.PROBE_GATE_NONE,
    ): List<Obtained> {
        val racers = (0 until RACERS).map { racer(it, lock, LONG_WAIT_MS, gate = gate, probeGate = probeGate) }
        pollUntilOrThrow("every racer to be ready", LIMIT, POLL, done = { it }) {
            (0 until RACERS).all { File(workspace, "ready-$it").exists() }
        }
        File(workspace, TunnelStartRaceMain.GO_FILE).createNewFile()
        return racers.map { process ->
            val finished = finish(process)
            assertThat(finished.exitCode).withFailMessage("%s", finished).isZero()
            val (port, reused) =
                finished.output
                    .lines()
                    .single { it.startsWith(TunnelStartRaceMain.RESULT) }
                    .split(' ')
                    .drop(1)
            Obtained(port.toInt(), reused.toBooleanStrict(), finished.errors.lines().any { it == WorkspaceTunnelLock.WAIT_NOTICE })
        }
    }

    private fun racer(
        id: Int,
        lock: String,
        waitMs: Long,
        action: String = TunnelStartRaceMain.ACTION_START,
        gate: String = "${TunnelStartRaceMain.GATE_HOLD}0",
        probeGate: String = TunnelStartRaceMain.PROBE_GATE_NONE,
    ): Process {
        val errors = File(workspace, "stderr-$id.txt")
        return ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").absolutePath,
            "-cp",
            System.getProperty("java.class.path"),
            TunnelStartRaceMain::class.java.name,
            workspace.absolutePath,
            "$id",
            "${PORT_BASE + id}",
            lock,
            "$waitMs",
            action,
            gate,
            probeGate,
        ).redirectError(errors).start().also { errorFiles[it] = errors }
    }

    private fun finish(process: Process): Finished {
        val output = process.inputStream.bufferedReader().readText()
        assertThat(process.waitFor(LIMIT.seconds, TimeUnit.SECONDS)).withFailMessage("a racer did not exit: %s", output).isTrue()
        return Finished(process.exitValue(), output, errorFiles.getValue(process).readText())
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

        /** The racer that starts the tunnel the others then find up; outside the ids of [race]. */
        const val SEED_ID = 9
        const val LONG_WAIT_MS = 60_000L
        const val SHORT_WAIT_MS = 500L

        /** Well under [LONG_WAIT_MS]: a lock a dead holder kept would fail the next command. */
        const val AFTER_KILL_WAIT_MS = 10_000L

        /** Gives every racer time to reach the lock while the first launches; the result does not depend on it. */
        const val RACE_HOLD_MS = 1_500L

        /** How long a stop must stay blocked behind the start that holds the lock. */
        val STOP_SETTLE: Duration = Duration.ofSeconds(1)
        val LIMIT: Duration = Duration.ofSeconds(60)
        val POLL: Duration = Duration.ofMillis(20)
    }
}
