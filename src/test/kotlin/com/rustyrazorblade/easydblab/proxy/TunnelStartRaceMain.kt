package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilWithin
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.stream.Stream
import kotlin.system.exitProcess

/**
 * One easy-db-lab command asking for, or stopping, a workspace's SOCKS tunnel, run in its own JVM by
 * [TunnelStartRaceTest], because only separate processes show the race of issue #1367.
 *
 * It runs the real [ProcessSocksProxyService.ensureRunning] or [ProcessSocksProxyService.stop] with a
 * fake launch: the launch appends `<pid> <port>` to [LAUNCHES_FILE] in the workspace, waits at its
 * gate, as a real start waits while it verifies, and returns a stand-in process under this JVM's
 * PID. Every process of the race sees each launched tunnel as running ([TunnelProcessControl] looks
 * it up in [LAUNCHES_FILE], and stopping it signals only a stand-in) and every probe succeeds, so a
 * second process that sees the first's record reuses it.
 *
 * The launch gate is one of: `hold:<ms>`, a fixed hold; [GATE_RELEASE], until the parent creates
 * [RELEASE_FILE]; or `launches:<n>`, until [LAUNCHES_FILE] holds n launches, so racers with no lock
 * all launch before any records its tunnel.
 *
 * It waits for the parent's [GO_FILE] after writing `ready-<id>`, and writes `entering-<id>` just
 * before it calls the service. A start prints `RESULT <port> <reused>` and a stop `STOP <result>`,
 * and it exits 0, or prints the failure and exits [FAILED].
 *
 * Arguments: the workspace, the racer's id, the port its launch would use, the lock ([LOCK_FILE] or
 * [LOCK_NONE], the control), the lock wait in ms, the action ([ACTION_START] or [ACTION_STOP]), the
 * launch gate and, optionally, the probe gate: [PROBE_GATE_NONE] (the default), `probes:<n>`, under
 * which each probe appends its racer to [PROBES_FILE] and passes only once n racers have probed, so
 * the probes of n racers pass only if they run at the same time, or `waiters:<n>`, the same for every
 * probe but a launcher's own, which pass at once.
 */
internal object TunnelStartRaceMain {
    /** The exit status when the service failed. */
    const val FAILED = 2

    /** The workspace file each fake launch appends its PID and port to. */
    const val LAUNCHES_FILE = "launches.txt"

    /** The workspace file the parent creates to start the racers. */
    const val GO_FILE = "go"

    /** The workspace file the parent creates to end a [GATE_RELEASE] launch. */
    const val RELEASE_FILE = "release"

    /** Run under the production [WorkspaceTunnelLock]. */
    const val LOCK_FILE = "file"

    /** Run with no lock at all: the control that shows the race. */
    const val LOCK_NONE = "none"

    /** Ask for the tunnel with [ProcessSocksProxyService.ensureRunning]. */
    const val ACTION_START = "start"

    /** Stop the tunnel with [ProcessSocksProxyService.stop]. */
    const val ACTION_STOP = "stop"

    /** The launch waits until the parent creates [RELEASE_FILE]. */
    const val GATE_RELEASE = "release"

    /** The prefix of a gate that holds for a fixed number of ms. */
    const val GATE_HOLD = "hold:"

    /** The prefix of a gate that waits until [LAUNCHES_FILE] holds that many launches. */
    const val GATE_LAUNCHES = "launches:"

    /** The workspace file each gated probe appends a line to. */
    const val PROBES_FILE = "probes.txt"

    /** Every probe passes at once. */
    const val PROBE_GATE_NONE = "none"

    /** The prefix of a probe gate that passes once [PROBES_FILE] holds that many probes. */
    const val PROBE_GATE_PROBES = "probes:"

    /**
     * The prefix of a probe gate that passes a launcher's own probes at once, and every other probe only
     * once [PROBES_FILE] holds that many of them.
     */
    const val PROBE_GATE_WAITERS = "waiters:"

    /** The prefix of the line a start prints when it got a tunnel. */
    const val RESULT = "RESULT"

    /** The prefix of the line a stop prints with its result. */
    const val STOP = "STOP"

    private val POLL: Duration = Duration.ofMillis(5)
    private val GATE_WAIT: Duration = Duration.ofSeconds(60)
    private val PROBE_GATE_WAIT: Duration = Duration.ofSeconds(15)
    private const val STOP_WAIT_MS = 50L

    private val gateway = ClusterHost(publicIp = "54.1.2.3", privateIp = "10.0.1.5", alias = "control0", availabilityZone = "us-east-1a")

    @JvmStatic
    fun main(args: Array<String>) {
        val workspace = File(args[0])
        val id = args[1]
        val port = args[2].toInt()
        val lock = args[3]
        val waitMs = args[4].toLong()
        val action = args[5]
        val gate = args[6]
        val probeGate = args.getOrElse(7) { PROBE_GATE_NONE }
        val context = Context(easyDbLabUserDirectory = File(workspace, "edl-user"), workingDirectory = workspace)
        val launches = File(workspace, LAUNCHES_FILE)
        val launched = AtomicBoolean(false)
        val sshConfig = context.workspaceFile(Constants.Workspace.SSH_CONFIG_FILE).absolutePath
        val tunnelLock =
            when (lock) {
                LOCK_FILE -> WorkspaceTunnelLock(workspace, Duration.ofMillis(waitMs))
                else -> NoTunnelLock
            }
        val service =
            ProcessSocksProxyService(
                context,
                { _, _, _ -> awaitProbeGate(probeGate, File(workspace, PROBES_FILE), launched.get()) },
                EventBus(),
                verifyDelay = Duration.ofMillis(1),
                processLauncher = { _, _ ->
                    launched.set(true)
                    val pid = ProcessHandle.current().pid()
                    Files.writeString(launches.toPath(), "$pid $port\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                    awaitGate(gate, workspace, launches)
                    StandInProcess(pid)
                },
                portSelector = { port },
                tunnelProcesses =
                    TunnelProcessControl(
                        lookup = { pid -> launchedPort(launches, pid)?.let { FakeTunnelProcess.tunnelScript(pid, it, sshConfig).handle } },
                        allProcesses = { Stream.empty() },
                        stopWait = Duration.ofMillis(STOP_WAIT_MS),
                    ),
                tunnelLock = tunnelLock,
            )

        File(workspace, "ready-$id").createNewFile()
        awaitFile(File(workspace, GO_FILE))
        File(workspace, "entering-$id").createNewFile()
        try {
            when (action) {
                ACTION_STOP -> println("$STOP ${service.stop()}")
                else -> service.ensureRunning(gateway).let { println("$RESULT ${it.localPort} ${it.reused}") }
            }
        } catch (e: IllegalStateException) {
            println("FAILED: ${e.message}")
            exitProcess(FAILED)
        }
    }

    /** Waits at the launch [gate]; see the class doc. */
    private fun awaitGate(
        gate: String,
        workspace: File,
        launches: File,
    ) {
        when {
            gate == GATE_RELEASE -> awaitFile(File(workspace, RELEASE_FILE))
            gate.startsWith(GATE_HOLD) -> Thread.sleep(gate.removePrefix(GATE_HOLD).toLong())
            gate.startsWith(GATE_LAUNCHES) -> {
                val wanted = gate.removePrefix(GATE_LAUNCHES).toInt()
                pollUntilOrThrow("$wanted launches", GATE_WAIT, POLL, done = { it }) {
                    launches.readLines().count { it.isNotBlank() } >= wanted
                }
            }
            else -> error("unknown launch gate '$gate'")
        }
    }

    /**
     * Passes the probe at the [probeGate]; see the class doc. A gated probe that does not see every
     * racer's probe within [PROBE_GATE_WAIT] fails, as a probe through a dead tunnel does.
     */
    private fun awaitProbeGate(
        probeGate: String,
        probes: File,
        launched: Boolean,
    ): Boolean =
        when {
            probeGate == PROBE_GATE_NONE -> true
            probeGate.startsWith(PROBE_GATE_WAITERS) && launched -> true
            probeGate.startsWith(PROBE_GATE_WAITERS) ->
                awaitProbes(probeGate.removePrefix(PROBE_GATE_WAITERS).toInt(), probes)
            probeGate.startsWith(PROBE_GATE_PROBES) -> awaitProbes(probeGate.removePrefix(PROBE_GATE_PROBES).toInt(), probes)
            else -> error("unknown probe gate '$probeGate'")
        }

    /**
     * Records this racer in [probes], then passes once [wanted] distinct racers have probed, or fails after
     * [PROBE_GATE_WAIT]. Racers, not probes, are counted, so one racer's repeated attempts cannot open the gate.
     */
    private fun awaitProbes(
        wanted: Int,
        probes: File,
    ): Boolean {
        Files.writeString(probes.toPath(), "${ProcessHandle.current().pid()}\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        return pollUntilWithin("$wanted probing racers", PROBE_GATE_WAIT, POLL, isTransient = { false }, done = { it }) {
            probes
                .readLines()
                .filter { it.isNotBlank() }
                .distinct()
                .size >= wanted
        }
    }

    private fun awaitFile(file: File) {
        pollUntilOrThrow("the parent to create ${file.absolutePath}", GATE_WAIT, POLL, done = { it }) { file.exists() }
    }

    /** The port the launch of [pid] recorded in [launches], or null when [pid] launched nothing. */
    private fun launchedPort(
        launches: File,
        pid: Long,
    ): Int? =
        launches
            .takeIf { it.isFile }
            ?.readLines()
            ?.map { it.split(' ') }
            ?.firstOrNull { it.size == 2 && it[0] == "$pid" }
            ?.get(1)
            ?.toInt()

    /** No lock: the control under which the racers run at once. */
    private object NoTunnelLock : TunnelLock {
        override fun <T> withLock(block: () -> T): T = block()
    }

    /** A launched tunnel that stays alive under [pid]; nothing reads its streams. */
    private class StandInProcess(
        private val pid: Long,
    ) : Process() {
        override fun pid(): Long = pid

        override fun isAlive(): Boolean = true

        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

        override fun getInputStream(): InputStream = InputStream.nullInputStream()

        override fun getErrorStream(): InputStream = InputStream.nullInputStream()

        override fun waitFor(): Int = error("a stand-in tunnel never exits")

        override fun exitValue(): Int = throw IllegalThreadStateException("a stand-in tunnel is still running")

        override fun destroy() = Unit
    }
}
