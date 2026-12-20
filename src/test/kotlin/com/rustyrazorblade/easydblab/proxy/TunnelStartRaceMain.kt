package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.events.EventBus
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.stream.Stream
import kotlin.system.exitProcess

/**
 * One easy-db-lab command asking for a workspace's SOCKS tunnel, run in its own JVM by
 * [TunnelStartRaceTest], because only separate processes show the race of issue #1367.
 *
 * It runs the real [ProcessSocksProxyService.ensureRunning] with a fake launch: the launch appends
 * `<pid> <port>` to [LAUNCHES_FILE] in the workspace, holds for a while, as a real start does while
 * it verifies, and returns a stand-in process under this JVM's PID. Every process of the race sees
 * each launched tunnel as running ([TunnelProcessControl] looks it up in [LAUNCHES_FILE]) and
 * every probe succeeds, so a second process that sees the first's record reuses it.
 *
 * It waits for the parent's [GO_FILE] after writing `ready-<id>`, so the racers enter
 * [ProcessSocksProxyService.ensureRunning] together. It prints `RESULT <port> <reused>` and exits 0,
 * or prints the failure and exits [FAILED].
 *
 * Arguments: the workspace, the racer's id, the port its launch would use, the lock
 * ([LOCK_FILE] or [LOCK_NONE], the control), the lock wait in ms, and the launch hold in ms.
 */
internal object TunnelStartRaceMain {
    /** The exit status when [ProcessSocksProxyService.ensureRunning] failed. */
    const val FAILED = 2

    /** The workspace file each fake launch appends its PID and port to. */
    const val LAUNCHES_FILE = "launches.txt"

    /** The workspace file the parent creates to start the racers. */
    const val GO_FILE = "go"

    /** Run under the production [WorkspaceTunnelLock]. */
    const val LOCK_FILE = "file"

    /** Run with no lock at all: the control that shows the race. */
    const val LOCK_NONE = "none"

    /** The prefix of the line a racer prints when it got a tunnel. */
    const val RESULT = "RESULT"

    private const val GO_POLL_MS = 5L
    private const val GO_WAIT_MS = 60_000L

    private val gateway = ClusterHost(publicIp = "54.1.2.3", privateIp = "10.0.1.5", alias = "control0", availabilityZone = "us-east-1a")

    @JvmStatic
    fun main(args: Array<String>) {
        val workspace = File(args[0])
        val id = args[1]
        val port = args[2].toInt()
        val lock = args[3]
        val waitMs = args[4].toLong()
        val holdMs = args[5].toLong()
        val context = Context(easyDbLabUserDirectory = File(workspace, "edl-user"), workingDirectory = workspace)
        val launches = File(workspace, LAUNCHES_FILE)
        val sshConfig = context.workspaceFile(Constants.Workspace.SSH_CONFIG_FILE).absolutePath
        val tunnelLock =
            when (lock) {
                LOCK_FILE -> WorkspaceTunnelLock(context.workspaceFile(Constants.Proxy.TUNNEL_LOCK_FILE), Duration.ofMillis(waitMs))
                else -> NoTunnelLock
            }
        val service =
            ProcessSocksProxyService(
                context,
                { _, _, _ -> true },
                EventBus(),
                verifyDelay = Duration.ofMillis(1),
                processLauncher = { _, _ ->
                    val pid = ProcessHandle.current().pid()
                    Files.writeString(launches.toPath(), "$pid $port\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                    Thread.sleep(holdMs)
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
        awaitGo(File(workspace, GO_FILE))
        try {
            val state = service.ensureRunning(gateway)
            println("$RESULT ${state.localPort} ${state.reused}")
        } catch (e: IllegalStateException) {
            println("FAILED: ${e.message}")
            exitProcess(FAILED)
        }
    }

    private const val STOP_WAIT_MS = 50L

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

    private fun awaitGo(go: File) {
        val deadline = System.currentTimeMillis() + GO_WAIT_MS
        while (!go.exists()) {
            check(System.currentTimeMillis() < deadline) { "the parent never created ${go.absolutePath}" }
            Thread.sleep(GO_POLL_MS)
        }
    }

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
