package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.events.EventBus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.ImageFromDockerfile
import org.testcontainers.images.builder.Transferable
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The tunnel probe against an `sshd` new enough (OpenSSH 9.8 and later) to penalize connections that
 * never log in, which is what every probe is.
 *
 * Concurrent commands in one workspace probe the tunnel in a burst. Without the node's sshd drop-in
 * (`node-tuning/sshd-easydblab.conf`), sshd blocks the probe's source after about 16 of them, the next
 * probes fail, and the CLI replaces a tunnel that worked, cutting off every request in flight through it
 * (issue 1367); with 10 or more at once, MaxStartups drops some as well. With the drop-in installed as node
 * setup installs it, every probe of a concurrent burst passes. The
 * run without it is the control: it shows the penalty is what makes probes fail.
 */
internal class TunnelProbeSshdPenaltyIntegrationTest {
    @TempDir
    lateinit var workspace: File

    private val scriptDirs = mutableListOf<File>()
    private val started = mutableListOf<ProcessHandle>()
    private val containers = mutableListOf<GenericContainer<*>>()
    private val probe = SocksTunnelReachabilityProbe(ProxyConstants.PROBE_ATTEMPT_TIMEOUT_MS)

    @AfterEach
    fun endEverythingStarted() {
        started.forEach { handle ->
            handle.descendants().forEach { it.destroyForcibly() }
            handle.destroyForcibly()
        }
        containers.forEach { it.stop() }
        scriptDirs.forEach { it.deleteRecursively() }
    }

    @ParameterizedTest(name = "drop-in installed: {0}")
    @ValueSource(booleans = [true, false])
    fun `a burst of tunnel probes passes only when sshd exempts the cluster's own sources`(dropInInstalled: Boolean) {
        val keys = SshKey(workspace)
        val sshd = startSshd(keys, dropInInstalled)
        val port = TunnelTestProcesses.freeTunnelPort()
        val logFile = File(workspace, "ssh.log")
        val tunnel = launchTunnel(workspace, port, writeSshConfig(workspace, sshd, keys), logFile)
        TunnelTestProcesses.awaitSsh(tunnel, port, logFile)
        awaitReachable(port, logFile)

        val failed = concurrentBurst(port)

        when (dropInInstalled) {
            true -> assertThat(failed).withFailMessage("$failed of $BURST probes failed with the drop-in: ${sshd.logs}").isZero()
            false -> assertThat(failed).withFailMessage("sshd never penalized the probes: ${sshd.logs}").isPositive()
        }
    }

    /** Runs [BURST] probes at once, as concurrent commands do, and counts the ones that failed. */
    private fun concurrentBurst(port: Int): Int {
        val pool = Executors.newFixedThreadPool(BURST)
        return try {
            val start = CountDownLatch(1)
            val probes = (1..BURST).map { pool.submit<Boolean> { start.await().let { probe.isReachable(port, SSHD_HOST, SSHD_PORT) } } }
            start.countDown()
            probes.count { !it.get(BURST_WAIT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun startSshd(
        keys: SshKey,
        dropInInstalled: Boolean,
    ): GenericContainer<*> {
        val container =
            GenericContainer(ImageFromDockerfile("edl-test-sshd-penalty", false).withFileFromString("Dockerfile", SSHD_DOCKERFILE))
                .withExposedPorts(SSHD_PORT)
                .withCopyToContainer(Transferable.of(keys.publicKey, AUTHORIZED_KEYS_MODE), "/root/.ssh/authorized_keys")
                .waitingFor(Wait.forListeningPort())
        if (dropInInstalled) container.withCopyToContainer(Transferable.of(packagedDropIn()), DROP_IN_PATH)
        containers += container
        container.start()
        return container
    }

    /** The drop-in exactly as the distribution packages it for node setup. */
    private fun packagedDropIn(): String {
        val resource = "${Constants.NodeTuning.RESOURCE_DIR}/${Constants.NodeTuning.SSHD_FILE}"
        val stream = javaClass.getResourceAsStream(resource) ?: error("the packaged sshd drop-in $resource is missing")
        return stream.use { it.readBytes().decodeToString() }
    }

    /** Starts `edl-socks-tunnel` exactly as [ProcessSocksProxyService] does. */
    private fun launchTunnel(
        workspace: File,
        port: Int,
        sshConfig: File,
        logFile: File,
    ): ProcessHandle {
        val script = TunnelTestProcesses.installScriptOnce().also { scriptDirs += it }
        TunnelTestProcesses.linkScript(script, workspace)
        val command =
            ProcessSocksProxyService(
                Context(easyDbLabUserDirectory = File(workspace, "edl-user"), workingDirectory = workspace),
                { _, _, _ -> false },
                EventBus(),
            ).buildTunnelCommand(port, sshConfig.absolutePath, logFile, HOST_ALIAS)
        return DefaultSshProcessLauncher.launch(command, logFile).toHandle().also { started += it }
    }

    private fun writeSshConfig(
        workspace: File,
        sshd: GenericContainer<*>,
        keys: SshKey,
    ): File =
        File(workspace, "sshConfig").apply {
            writeText(
                """
                |Host $HOST_ALIAS
                |  Hostname ${sshd.host}
                |  Port ${sshd.getMappedPort(SSHD_PORT)}
                |  User root
                |  IdentityFile ${keys.privateKey.absolutePath}
                |  IdentitiesOnly yes
                |  IdentityAgent none
                |  BatchMode yes
                |  StrictHostKeyChecking no
                |  UserKnownHostsFile /dev/null
                |
                """.trimMargin(),
            )
        }

    /** Waits for the first probe that passes; every probe before it counts toward the penalty too. */
    private fun awaitReachable(
        port: Int,
        logFile: File,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TunnelTestProcesses.SSH_WAIT_SECONDS)
        while (!probe.isReachable(port, SSHD_HOST, SSHD_PORT)) {
            check(System.nanoTime() < deadline) { "the tunnel on port $port never carried traffic: ${logFile.readText()}" }
            Thread.sleep(POLL_MS)
        }
    }

    /** A fresh ed25519 key pair the container's root accepts. */
    private class SshKey(
        directory: File,
    ) {
        val privateKey = File(directory, "id_ed25519")
        val publicKey: String

        init {
            val keygen = ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", privateKey.absolutePath).inheritIO().start()
            check(keygen.waitFor() == 0) { "ssh-keygen failed" }
            publicKey = File(directory, "id_ed25519.pub").readText()
        }
    }

    companion object {
        private const val HOST_ALIAS = "control0"
        private const val SSHD_PORT = 22

        /** The probe's target through the tunnel: the container's own `sshd`. */
        private const val SSHD_HOST = "127.0.0.1"

        /**
         * More probes than sshd's defaults allow from one source (PerSourcePenalties min:15, noauth:1) and
         * more than it lets wait to log in at once (MaxStartups 10:30:100).
         */
        private const val BURST = 40
        private const val POLL_MS = 100L
        private const val BURST_WAIT_SECONDS = 30L

        /** `0600`: sshd refuses an `authorized_keys` others can write. */
        private const val AUTHORIZED_KEYS_MODE = 384

        private const val DROP_IN_PATH = "/etc/ssh/sshd_config.d/50-easydblab.conf"

        /**
         * An Alpine 3.22 `sshd` (OpenSSH 10.0, which has PerSourcePenalties on by default) that reads
         * `sshd_config.d` first, as Ubuntu's does. The base is pinned by the digest of the alpine:3.22
         * image index, so every architecture gets the same image.
         */
        private val SSHD_DOCKERFILE =
            """
            FROM alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f
            RUN apk add --no-cache openssh-server \
             && ssh-keygen -A \
             && mkdir -p /etc/ssh/sshd_config.d /root/.ssh \
             && sed -i '1i Include /etc/ssh/sshd_config.d/*.conf' /etc/ssh/sshd_config \
             && chmod 700 /root/.ssh
            CMD ["/usr/sbin/sshd", "-D", "-e", "-o", "AllowTcpForwarding=yes", "-o", "PermitRootLogin=prohibit-password", "-o", "PasswordAuthentication=no"]
            """.trimIndent()
    }
}
