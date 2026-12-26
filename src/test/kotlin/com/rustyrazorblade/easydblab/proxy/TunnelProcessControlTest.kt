package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * [TunnelProcessControl] signals a recorded PID only when it is still the recorded `edl-socks-tunnel`,
 * and a stop leaves neither the script nor its `ssh` running.
 */
internal class TunnelProcessControlTest {
    private val recorded =
        Socks5ProxyStateFile(
            pid = PID.toInt(),
            port = PORT,
            controlHost = "control0",
            controlIP = "10.0.1.5",
            clusterName = "lab",
            startTime = "2026-10-09T10:30:00Z",
            sshConfig = SSH_CONFIG,
        )

    /** A control whose lookup finds only [process], and whose process list holds only [running]. */
    private fun control(
        process: FakeTunnelProcess?,
        running: List<FakeTunnelProcess> = listOfNotNull(process),
    ) = TunnelProcessControl(
        lookup = { pid -> process?.takeIf { it.pid == pid }?.handle },
        allProcesses = { running.map { it.handle }.stream() },
        stopWait = Duration.ofMillis(50),
    )

    private fun ssh(endsOnSignal: Boolean = true) = FakeTunnelProcess.ssh(SSH_PID, PORT, SSH_CONFIG, endsOnSignal)

    @Test
    fun `an ssh the loop starts while TERM goes unanswered is ended too, and the stop succeeds`() {
        val ssh = ssh()
        val restarted = FakeTunnelProcess.ssh(SSH_PID + 1, PORT, SSH_CONFIG)
        val tunnel =
            FakeTunnelProcess.tunnelScript(
                PID,
                PORT,
                SSH_CONFIG,
                endsOnlyWhenForced = true,
                children = listOf(ssh),
                startsOnIgnoredTerm = restarted,
            )

        val result = control(tunnel).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.Stopped(PID.toInt()))
        assertThat(restarted.signals).withFailMessage("the ssh started during the ignored TERM was never signaled").isPositive()
        assertThat(restarted.handle.isAlive).withFailMessage("the ssh started during the ignored TERM was left running").isFalse()
        assertThat(ssh.handle.isAlive).isFalse()
    }

    @Test
    fun `the orphaned ssh of a killed script is found by its port and sshConfig and stopped`() {
        val orphan = ssh()
        val otherPort = FakeTunnelProcess.ssh(SSH_PID + 1, PORT + 1, SSH_CONFIG)
        val otherConfig = FakeTunnelProcess.ssh(SSH_PID + 2, PORT, "/elsewhere/sshConfig")

        val result = control(process = null, running = listOf(orphan, otherPort, otherConfig)).stop(recorded)

        // The PID reported is the one that was stopped: the orphan's, not the dead script's.
        assertThat(result).isEqualTo(TunnelStopResult.Stopped(SSH_PID.toInt()))
        assertThat(orphan.handle.isAlive).isFalse()
        assertThat(otherPort.signals + otherConfig.signals).isZero()
    }

    @Test
    fun `the orphaned ssh is stopped when the script's PID now belongs to another program`() {
        val other = FakeTunnelProcess(PID, "/bin/sleep", listOf("60"))
        val orphan = ssh()

        val result = control(other, running = listOf(other, orphan)).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.Stopped(SSH_PID.toInt()))
        assertThat(orphan.handle.isAlive).isFalse()
        assertThat(other.signals).isZero()
    }

    @Test
    fun `an orphaned ssh that will not end is reported with its own PID`() {
        val hung = ssh(endsOnSignal = false)

        val result = control(process = null, running = listOf(hung)).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.StopFailed(SSH_PID.toInt()))
        assertThat(hung.signals).isEqualTo(2)
    }

    @Test
    fun `an ssh whose dynamic forward is not on 127 0 0 1 at the recorded port is not taken for the tunnel's ssh`() {
        val otherAddress =
            FakeTunnelProcess(SSH_PID, "/usr/bin/ssh", listOf("-N", "-D", "[::1]:$PORT", "-F", SSH_CONFIG, "control0"))
        val anyAddress = FakeTunnelProcess(SSH_PID + 1, "/usr/bin/ssh", listOf("-N", "-D", "$PORT", "-F", SSH_CONFIG, "control0"))

        val result = control(process = null, running = listOf(otherAddress, anyAddress)).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(otherAddress.signals + anyAddress.signals).isZero()
    }

    @Test
    fun `status is RUNNING only while the recorded PID is the recorded tunnel script`() {
        val tunnel = FakeTunnelProcess.tunnelScript(PID, PORT, SSH_CONFIG)

        assertThat(control(tunnel).status(recorded)).isEqualTo(RecordedTunnelStatus.RUNNING)
        assertThat(tunnel.signals).isZero()
    }

    @Test
    fun `status is PID_REUSED when a live process holds the PID but is not the recorded script`() {
        val other = FakeTunnelProcess(PID, "/bin/sleep", listOf("60"))
        val otherPort = FakeTunnelProcess.tunnelScript(PID, PORT + 1, SSH_CONFIG)
        val unreported = FakeTunnelProcess(PID, "/bin/sh", arguments = null)

        assertThat(control(other).status(recorded)).isEqualTo(RecordedTunnelStatus.PID_REUSED)
        assertThat(control(otherPort).status(recorded)).isEqualTo(RecordedTunnelStatus.PID_REUSED)
        assertThat(control(unreported).status(recorded)).isEqualTo(RecordedTunnelStatus.PID_REUSED)
        assertThat(other.signals + otherPort.signals + unreported.signals).isZero()
    }

    @Test
    fun `status is GONE when no live process holds the PID`() {
        val ended = FakeTunnelProcess.tunnelScript(PID, PORT, SSH_CONFIG).apply { handle.destroy() }

        assertThat(control(null).status(recorded)).isEqualTo(RecordedTunnelStatus.GONE)
        assertThat(control(ended).status(recorded)).isEqualTo(RecordedTunnelStatus.GONE)
    }

    @Test
    fun `status by PID, port and sshConfig is RUNNING only for the tunnel script with that port and sshConfig`() {
        val tunnel = FakeTunnelProcess.tunnelScript(PID, PORT, SSH_CONFIG)

        assertThat(control(tunnel).status(PID, PORT, SSH_CONFIG)).isEqualTo(RecordedTunnelStatus.RUNNING)
        assertThat(control(tunnel).status(PID, PORT + 1, SSH_CONFIG)).isEqualTo(RecordedTunnelStatus.PID_REUSED)
        assertThat(control(tunnel).status(PID, PORT, "/elsewhere/sshConfig")).isEqualTo(RecordedTunnelStatus.PID_REUSED)
        assertThat(tunnel.signals).isZero()
    }

    @Test
    fun `status by PID, port and sshConfig is PID_REUSED for another program and GONE for no process`() {
        val other = FakeTunnelProcess(PID, "/bin/sleep", listOf("60"))

        assertThat(control(other).status(PID, PORT, SSH_CONFIG)).isEqualTo(RecordedTunnelStatus.PID_REUSED)
        assertThat(control(null).status(PID, PORT, SSH_CONFIG)).isEqualTo(RecordedTunnelStatus.GONE)
        assertThat(other.signals).isZero()
    }

    @Test
    fun `a process that only names the port and sshConfig is not taken for the tunnel's ssh`() {
        val notSsh = FakeTunnelProcess(SSH_PID, "/usr/bin/nc", listOf("-D", "127.0.0.1:$PORT", "-F", SSH_CONFIG))
        val unreported = FakeTunnelProcess(SSH_PID + 1, "/usr/bin/ssh", arguments = null)

        val result = control(process = null, running = listOf(notSsh, unreported)).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(notSsh.signals + unreported.signals).isZero()
    }

    @Test
    fun `stops the recorded tunnel script and its ssh`() {
        val ssh = ssh()
        val tunnel = FakeTunnelProcess.tunnelScript(PID, PORT, SSH_CONFIG, children = listOf(ssh))

        val result = control(tunnel).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.Stopped(PID.toInt()))
        assertThat(tunnel.handle.isAlive).isFalse()
        assertThat(ssh.handle.isAlive).isFalse()
    }

    @Test
    fun `a tunnel script that ends only when killed does not leave its ssh running`() {
        val ssh = ssh()
        val tunnel = FakeTunnelProcess.tunnelScript(PID, PORT, SSH_CONFIG, endsOnlyWhenForced = true, children = listOf(ssh))

        val result = control(tunnel).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.Stopped(PID.toInt()))
        assertThat(tunnel.handle.isAlive).isFalse()
        assertThat(ssh.handle.isAlive).withFailMessage("the killed script's ssh must be killed too").isFalse()
    }

    @Test
    fun `a tunnel whose ssh will not end is reported as not stopped, by the ssh's PID, the one left to kill`() {
        val hungSsh = ssh(endsOnSignal = false)
        val tunnel = FakeTunnelProcess.tunnelScript(PID, PORT, SSH_CONFIG, endsOnlyWhenForced = true, children = listOf(hungSsh))

        val result = control(tunnel).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.StopFailed(SSH_PID.toInt()))
    }

    @Test
    fun `a PID that is gone is not running`() {
        assertThat(control(null).stop(recorded)).isEqualTo(TunnelStopResult.NotRunning)
    }

    @Test
    fun `a PID now held by another program is left alone`() {
        val other = FakeTunnelProcess(PID, "/bin/sleep", listOf("60"))

        val result = control(other).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(other.signals).isZero()
    }

    @Test
    fun `a shell running another script with the same arguments is left alone`() {
        val other =
            FakeTunnelProcess(
                PID,
                "/bin/sh",
                listOf("/work/bin/other-script", "$PORT", SSH_CONFIG, "2", "/work/logs/socks5-proxy.log", "control0"),
            )

        val result = control(other).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(other.signals).isZero()
    }

    @Test
    fun `a tunnel script for another port or sshConfig is left alone`() {
        val otherPort = FakeTunnelProcess.tunnelScript(PID, PORT + 1, SSH_CONFIG)
        val otherConfig = FakeTunnelProcess.tunnelScript(PID, PORT, "/elsewhere/sshConfig")

        assertThat(control(otherPort).stop(recorded)).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(control(otherConfig).stop(recorded)).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(otherPort.signals + otherConfig.signals).isZero()
    }

    @Test
    fun `an ssh whose tunnel script still runs is neither the recorded script nor an orphan, and is left alone`() {
        val bare = FakeTunnelProcess.ssh(PID, PORT, SSH_CONFIG)
        val itsScript = FakeTunnelProcess.tunnelScript(SSH_PID, PORT, SSH_CONFIG, children = listOf(bare))

        assertThat(control(bare, running = listOf(bare, itsScript)).stop(recorded)).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(bare.signals + itsScript.signals).isZero()
    }

    @Test
    fun `a forked child of the running tunnel's ssh is not taken for an orphan`() {
        // Between fork and exec, the child ssh forks for its ProxyCommand has ssh's own arguments.
        val forked = FakeTunnelProcess.ssh(SSH_PID + 1, PORT, SSH_CONFIG)
        val ssh = FakeTunnelProcess.ssh(SSH_PID, PORT, SSH_CONFIG, children = listOf(forked))
        val script = FakeTunnelProcess.tunnelScript(PID + 1, PORT, SSH_CONFIG, children = listOf(ssh))

        val result = control(process = null, running = listOf(script, ssh, forked)).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(script.signals + ssh.signals + forked.signals).isZero()
    }

    @Test
    fun `a shell whose arguments the OS does not report is left alone`() {
        val unknown = FakeTunnelProcess(PID, "/bin/sh", arguments = null)

        assertThat(control(unknown).stop(recorded)).isEqualTo(TunnelStopResult.NotRunning)
        assertThat(unknown.signals).isZero()
    }

    @Test
    fun `a tunnel script that will not end is reported after a gentle and a forced signal`() {
        val hung = FakeTunnelProcess.tunnelScript(PID, PORT, SSH_CONFIG, endsOnSignal = false)

        val result = control(hung).stop(recorded)

        assertThat(result).isEqualTo(TunnelStopResult.StopFailed(PID.toInt()))
        assertThat(hung.signals).isEqualTo(2)
    }

    @Test
    fun `a real process that is not the tunnel script is not signaled`() {
        val sleeper = ProcessBuilder("sleep", "60").start()
        try {
            val result = TunnelProcessControl().stop(recorded.copy(pid = sleeper.pid().toInt()))

            assertThat(result).isEqualTo(TunnelStopResult.NotRunning)
            assertThat(sleeper.isAlive).isTrue()
        } finally {
            sleeper.destroyForcibly()
        }
    }

    /**
     * A real tunnel script whose `sleep` is a process this JVM did not start, as every tunnel process
     * is in production. The JDK's `onExit` first looks at such a process after 300 ms, so a stop that
     * waited on it took at least that long (issue #1404).
     */
    @Test
    fun `a stop does not wait out the JDK's first look at a process this JVM did not start`(
        @TempDir dir: File,
    ) {
        val script =
            File(dir, Constants.ToolWrappers.TUNNEL_SCRIPT).apply {
                writeText("#!/bin/sh\nsleep 300 &\nwait\n")
            }
        val tunnel = ProcessBuilder("/bin/sh", script.absolutePath, "$PORT", SSH_CONFIG).start()
        try {
            val sleep = awaitDescendant(tunnel)
            val started = System.nanoTime()

            val result = TunnelProcessControl().stop(recorded.copy(pid = tunnel.pid().toInt()))

            val millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertThat(result).isEqualTo(TunnelStopResult.Stopped(tunnel.pid().toInt()))
            assertThat(sleep.isAlive).isFalse()
            assertThat(millis).isLessThan(JDK_FIRST_NON_CHILD_LOOK_MS)
        } finally {
            tunnel.descendants().forEach { it.destroyForcibly() }
            tunnel.destroyForcibly()
        }
    }

    private fun awaitDescendant(process: Process): ProcessHandle {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LIMIT_SECONDS)
        while (System.nanoTime() < deadline) {
            process
                .descendants()
                .findFirst()
                .orElse(null)
                ?.let { return it }
            Thread.sleep(POLL_MS)
        }
        error("the tunnel script never started its sleep")
    }

    private companion object {
        const val JDK_FIRST_NON_CHILD_LOOK_MS = 300L
        const val LIMIT_SECONDS = 10L
        const val POLL_MS = 20L
        const val PID = 4242L
        const val SSH_PID = 4243L
        const val PORT = 41234
        const val SSH_CONFIG = "/work/sshConfig"
    }
}
