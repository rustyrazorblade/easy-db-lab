package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.writeTextAtomically
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.retry.RetryPolicies
import com.rustyrazorblade.easydblab.kernel.retry.pollUntil
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.BindException
import java.net.InetSocketAddress
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private val log = KotlinLogging.logger {}

/** TCP port the control node's own `sshd` listens on — the end-to-end reachability target. */
internal const val SSH_PORT = 22

/** Matches `ssh -v` diagnostic lines (`debug1:`, `debug2:`, `debug3:`) so they can be dropped. */
private val SSH_DEBUG_LINE = Regex("""^debug\d*:.*""")

/**
 * Reduces an `ssh -v` transcript to the lines most likely to explain a failure.
 *
 * `ssh -v` prefixes its chatter with `debug1:`/`debug2:`/`debug3:`; genuine errors and warnings
 * (a changed host key, "Permission denied", "Connection refused") are emitted WITHOUT that prefix.
 * Dropping the debug-prefixed lines and keeping the tail of the remainder surfaces whatever the
 * real cause was without hardcoding a list of known error strings.
 *
 * @param tailLines how many trailing non-debug, non-blank lines to keep.
 */
internal fun stripSshDebugNoise(
    lines: List<String>,
    tailLines: Int,
): List<String> =
    lines
        .filterNot { SSH_DEBUG_LINE.matches(it) }
        .filter { it.isNotBlank() }
        .takeLast(tailLines)

/**
 * What `ssh` prints when its `-D` listener cannot bind: `cannot listen to port: <port>`, once no address
 * of the forward could be bound. Its `bind [<address>]:<port>: Address already in use` line names one
 * address only; with `-v` ssh prints it while it binds another address and keeps running, so it is not
 * matched.
 */
private val LOCAL_PORT_BIND_FAILURE = Regex("""cannot listen to port""")

/**
 * Whether an `ssh` transcript shows the dynamic forward failed because its local port was already
 * bound by another process — the one ssh failure a fresh port fixes.
 */
internal fun isLocalPortBindFailure(transcript: List<String>): Boolean = transcript.any { LOCAL_PORT_BIND_FAILURE.containsMatchIn(it) }

/** [instant] in UTC to the second, the timestamp every line of the tunnel log starts with. */
private fun utcSeconds(instant: Instant): String = DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.SECONDS))

/**
 * SOCKS5 proxy service that launches a detached `<workspace>/bin/edl-socks-tunnel` OS process, which
 * runs `ssh -N -D 127.0.0.1:<port>` and starts it again on the same port when its connection dies.
 *
 * Unlike the previous in-process implementation, the tunnel process outlives the JVM. Its PID is the
 * one recorded, and [TunnelProcessControl] stops it and its ssh together.
 * On each [ensureRunning] call the service checks its in-memory tunnel, then `.socks5-proxy-state`,
 * for a reusable process (the PID still the recorded tunnel script + same controlIP + same sshConfig
 * path + the tunnel verified end-to-end by the [TunnelReachabilityProbe]) before starting a new one. A live ssh whose tunnel
 * no longer reaches the control node is a zombie tunnel and is never reused: it is stopped, a fresh
 * proxy is started instead, and that start fails the calling command if it cannot be verified either.
 * When started, the proxy port is published via the private [Constants.Proxy.PORT_PROPERTY] system
 * property. The clients that need the tunnel (fabric8 K8s, OkHttp) read that port and configure the
 * SOCKS proxy explicitly. We deliberately do NOT set the standard `socksProxyHost`/`socksProxyPort`
 * properties — those would make java.net route every socket (including the AWS SDK / S3) through the
 * tunnel, which breaks direct AWS access on corporate networks.
 *
 * Each verified start or reuse also records the port and the script's PID in the workspace's
 * [ProxyEnvFile], which is where the shell-side tool wrappers read them; a start removes the old ones
 * first, so a failed start leaves none recorded. The state file is replaced atomically, so a reader
 * never sees a partial one.
 *
 * A recorded tunnel that is replaced changes the port a browser must use, so the replacement is
 * reported here, with [Event.Proxy.TunnelReplaced], for every caller; so is a replaced tunnel that
 * will not stop. The service emits these itself because each of its callers reaches the tunnel
 * through [ensureRunning], and the stop failure happens before a new start that may then fail.
 *
 * The process is killed at cluster teardown by the `Down` command via `cleanupSocks5Proxy()`.
 *
 * A start, a replacement and [stop] each run whole under [tunnelLock], an OS lock on the workspace's
 * [Constants.Proxy.TUNNEL_LOCK_FILE] in production. Without it, concurrent commands in one workspace
 * each found no reusable tunnel, started their own and stopped each other's as stale (issue #1367);
 * with it, the later commands wait and then reuse the tunnel the first one recorded. A reuse that
 * changes no record and passes its probe takes no lock, so commands that find the tunnel up run
 * their probes at the same time instead of one after another.
 *
 * @param eventBus where the replacement of a recorded tunnel is reported
 * @param verifyAttempts how many times a fresh tunnel is probed before it counts as failed, read when
 *   a tunnel is verified, not when the service is built (the route reads the profile); the
 *   SSH route supplies it, because a tunnel over SSM Session Manager takes far longer to come up
 * @param connectFailureHint the SSH route's sentence on why ssh may never connect, added to the
 *   failure of a fresh tunnel whose ssh was still connecting when the verify window ended; it is
 *   asked for when that failure is built, so it reflects the cluster state at that time
 * @param reuseProbe the probe the locked reuse check of a running tunnel makes, with the longer
 *   [ProxyConstants.REUSE_PROBE_ATTEMPT_TIMEOUT_MS] budget per attempt in production
 * @param reuseVerifyDelay the wait between two probes of that check
 * @param tunnelLock the workspace's cross-process critical section for a start, a reuse or a stop
 */
class ProcessSocksProxyService(
    private val context: Context,
    private val reachabilityProbe: TunnelReachabilityProbe,
    private val eventBus: EventBus,
    private val verifyDelay: Duration = Duration.ofMillis(VERIFY_DELAY_MS),
    private val processLauncher: SshProcessLauncher = DefaultSshProcessLauncher,
    private val portSelector: LocalPortSelector = LoopbackPortSelector(),
    private val verifyAttempts: () -> Int = { Constants.Proxy.DIRECT_TUNNEL_VERIFY_ATTEMPTS },
    private val envFile: ProxyEnvFile = ProxyEnvFile(context.workingDirectory),
    private val tunnelProcesses: TunnelProcessControl = TunnelProcessControl(),
    private val clock: Clock = Clock.systemUTC(),
    private val toolWrappers: ToolWrapperInstaller = ToolWrapperInstaller(),
    private val connectFailureHint: () -> String? = { null },
    private val tunnelLock: TunnelLock = WorkspaceTunnelLock(context.workingDirectory),
    private val reuseProbe: TunnelReachabilityProbe = reachabilityProbe,
    private val reuseVerifyDelay: Duration = Duration.ofMillis(ProxyConstants.REUSE_VERIFY_DELAY_MS),
) : SocksProxyService {
    companion object {
        private const val VERIFY_DELAY_MS = 500L
        private const val VERIFY_CONNECT_TIMEOUT_MS = 1000
        private const val SSH_ERROR_TAIL_LINES = 15
        private const val LOGS_DIR = "logs"
        private val json = Json { prettyPrint = true }
    }

    private val lock = ReentrantLock()
    private var state: SocksProxyState? = null
    private var pid: Int = 0

    /** The tunnel that last passed the end-to-end probe in this process, and when it passed. */
    private data class VerifiedTunnel(
        val pid: Int,
        val port: Int,
        val at: Instant,
    )

    private var lastVerified: VerifiedTunnel? = null

    /** What the reuse check found for one source of a tunnel: the in-memory one, or the state file's. */
    private sealed interface TunnelCheck {
        /** The tunnel is kept; [state] is what the caller gets. */
        data class Reused(
            val state: SocksProxyState,
        ) : TunnelCheck

        /** The tunnel [pid] on [port] was not reusable for [reason], and a stop was asked of it. */
        data class Replaced(
            val pid: Int,
            val port: Int,
            val reason: Event.Proxy.ReplaceReason,
        ) : TunnelCheck

        /** There was no tunnel to check. */
        data object Absent : TunnelCheck
    }

    /**
     * The tunnel to [gatewayHost]: the in-memory one or the recorded one when it is still reusable,
     * else a new one.
     *
     * A tunnel that is up, fully recorded and passes the probe is reused without [tunnelLock]
     * ([reuseWithoutLock]), so concurrent commands that find the tunnel up never wait on one another's
     * probes (issue #1367). Anything else, a start, a replacement or a reuse that must record the
     * tunnel again, runs whole under [tunnelLock]: the check is made again there, so a concurrent
     * command waits and then reuses the tunnel the first one recorded.
     */
    override fun ensureRunning(gatewayHost: ClusterHost): SocksProxyState = ensureRunning(gatewayHost, mayRecheck = true)

    /**
     * When the tunnel record changed while this command waited for [tunnelLock] (another command started
     * or replaced the tunnel), the command leaves the lock and checks again without it, once, so commands
     * that queued behind one start verify its tunnel at the same time rather than one after another.
     */
    private fun ensureRunning(
        gatewayHost: ClusterHost,
        mayRecheck: Boolean,
    ): SocksProxyState {
        val seen = envFile.read().tunnel
        return when (val lockFree = lock.withLock { checkWithoutLock(gatewayHost) }) {
            is LockFreeCheck.Reused -> lockFree.state
            is LockFreeCheck.Undecided ->
                tunnelLock.withLock {
                    lock.withLock {
                        when {
                            mayRecheck && envFile.read().tunnel != seen -> null
                            else -> ensureRunningLocked(gatewayHost, lockFree.failedProbe)
                        }
                    }
                } ?: ensureRunning(gatewayHost, mayRecheck = false)
        }
    }

    /** A tunnel by its script's [pid] and its local [port]. */
    private data class TunnelId(
        val pid: Int,
        val port: Int,
    )

    /** What the check without [tunnelLock] found. */
    private sealed interface LockFreeCheck {
        /** The tunnel is up, recorded and verified; [state] is what the caller gets. */
        data class Reused(
            val state: SocksProxyState,
        ) : LockFreeCheck

        /**
         * The locked check decides. [failedProbe] is the tunnel that failed its one probe here, if one
         * did, so the locked check gives it only the rest of its [ProxyConstants.REUSE_TUNNEL_VERIFY_ATTEMPTS].
         */
        data class Undecided(
            val failedProbe: TunnelId?,
        ) : LockFreeCheck
    }

    /**
     * Whether a tunnel to [gatewayHost] can be reused with no change to any record: the in-memory
     * tunnel or, failing that, the one in `.socks5-proxy-state`, when its PID is still the recorded
     * script, it is to the same control node with the same `sshConfig`, the env file already records
     * its port and PID, and it is freshly verified or passes one probe. Anything else is left to the
     * locked check, which decides with the full probe whether to reuse, record or replace.
     *
     * It never stops a tunnel and never writes the env file or the state file, so it cannot undo what a
     * concurrent start under the lock records. A tunnel that is reused here is still verified.
     */
    private fun checkWithoutLock(gatewayHost: ClusterHost): LockFreeCheck {
        val current = state
        if (current != null && isInMemoryRecordable(current, gatewayHost)) {
            return when {
                isFreshlyVerified(pid, current.localPort) || probesOnce(pid, current.localPort, gatewayHost) ->
                    LockFreeCheck.Reused(current.copy(reused = true))
                else -> LockFreeCheck.Undecided(TunnelId(pid, current.localPort))
            }
        }
        val loaded =
            readStateFile(context.workspaceFile(Constants.Vpc.SOCKS5_PROXY_STATE_FILE))
                ?.takeIf { !isInMemoryRecord(it) && isRecordedReusable(it, gatewayHost) }
                ?: return LockFreeCheck.Undecided(failedProbe = null)
        return when {
            probesOnce(loaded.pid, loaded.port, gatewayHost) -> LockFreeCheck.Reused(adopt(loaded, gatewayHost))
            else -> LockFreeCheck.Undecided(TunnelId(loaded.pid, loaded.port))
        }
    }

    /** Whether the in-memory tunnel [current] is to [gatewayHost], still its script, and the one the env file records. */
    private fun isInMemoryRecordable(
        current: SocksProxyState,
        gatewayHost: ClusterHost,
    ): Boolean =
        current.gatewayHost.privateIp == gatewayHost.privateIp &&
            inMemoryStatus() == RecordedTunnelStatus.RUNNING &&
            envFile.read().tunnel == RecordedTunnel(current.localPort, pid.toLong())

    /** Whether the recorded tunnel [loaded] is this workspace's to [gatewayHost], still its script, and the one the env file records. */
    private fun isRecordedReusable(
        loaded: Socks5ProxyStateFile,
        gatewayHost: ClusterHost,
    ): Boolean =
        loaded.sshConfig == context.workspaceFile(Constants.Workspace.SSH_CONFIG_FILE).absolutePath &&
            loaded.controlIP == gatewayHost.privateIp &&
            envFile.read().tunnel == RecordedTunnel(loaded.port, loaded.pid.toLong()) &&
            tunnelProcesses.status(loaded) == RecordedTunnelStatus.RUNNING

    /** Whether [loaded] records the in-memory tunnel: the same PID and port. */
    private fun isInMemoryRecord(loaded: Socks5ProxyStateFile): Boolean = state?.localPort == loaded.port && pid == loaded.pid

    /** Whether the tunnel [tunnelPid] on [port] passes one probe; a pass starts a new freshness window. */
    private fun probesOnce(
        tunnelPid: Int,
        port: Int,
        gatewayHost: ClusterHost,
    ): Boolean = reachabilityProbe.isReachable(port, gatewayHost.privateIp, SSH_PORT).also { if (it) markVerified(tunnelPid, port) }

    /** Makes the verified recorded tunnel [loaded] this process's tunnel and publishes its port; the reused state. */
    private fun adopt(
        loaded: Socks5ProxyStateFile,
        gatewayHost: ClusterHost,
    ): SocksProxyState {
        log.info { "Reusing existing SOCKS5 proxy on port ${loaded.port} [PID ${loaded.pid}]" }
        val reused = buildProxyState(loaded.port, gatewayHost).copy(reused = true)
        state = reused
        pid = loaded.pid
        markVerified(loaded.pid, loaded.port)
        applySystemProperties(loaded.port)
        return reused
    }

    /**
     * The whole check, reuse or start and record, under [tunnelLock]. [failedProbe] is the tunnel that
     * failed its one probe in [checkWithoutLock], if one did.
     */
    private fun ensureRunningLocked(
        gatewayHost: ClusterHost,
        failedProbe: TunnelId?,
    ): SocksProxyState {
        val inMemory = state?.let { checkInMemory(it, gatewayHost, failedProbe) } ?: TunnelCheck.Absent
        if (inMemory is TunnelCheck.Reused) return inMemory.state

        val stateFile = context.workspaceFile(Constants.Vpc.SOCKS5_PROXY_STATE_FILE)
        val sshConfigPath = context.workspaceFile(Constants.Workspace.SSH_CONFIG_FILE).absolutePath
        val recorded = checkStateFile(stateFile, gatewayHost, sshConfigPath, inMemory as? TunnelCheck.Replaced, failedProbe)
        if (recorded is TunnelCheck.Reused) return recorded.state

        val started = startNewProxy(gatewayHost, sshConfigPath, stateFile)
        // The in-memory tunnel is the one the caller was using, so its reason comes first.
        (inMemory as? TunnelCheck.Replaced ?: recorded as? TunnelCheck.Replaced)?.let { replaced ->
            eventBus.emit(Event.Proxy.TunnelReplaced(replaced.port, started.localPort, replaced.reason))
        }
        return started
    }

    /**
     * The tunnel recorded in [stateFile], reused when it is still valid; otherwise it is stopped and
     * reported as replaced. A missing or unreadable state file has no tunnel to check.
     *
     * A record of the tunnel the in-memory check has just replaced ([replacedInMemory], the same PID and
     * port) is not judged again: it was already stopped once, and a tunnel that would not stop must be
     * neither stopped and reported a second time nor reused after it was reported superseded.
     */
    private fun checkStateFile(
        stateFile: File,
        gatewayHost: ClusterHost,
        sshConfigPath: String,
        replacedInMemory: TunnelCheck.Replaced?,
        failedProbe: TunnelId?,
    ): TunnelCheck {
        val loaded = readStateFile(stateFile) ?: return TunnelCheck.Absent
        if (replacedInMemory != null && loaded.pid == replacedInMemory.pid && loaded.port == replacedInMemory.port) {
            return TunnelCheck.Absent
        }
        val reason = staleReason(loaded, gatewayHost, sshConfigPath, failedProbe)
        if (reason == null) {
            val reused = adopt(loaded, gatewayHost)
            envFile.recordTunnel(loaded.port, loaded.pid.toLong())
            return TunnelCheck.Reused(reused)
        }
        log.info { "Stale SOCKS5 proxy state (${reason.description}), starting fresh" }
        // startNewProxy() overwrites the state file with a new PID, so this tunnel becomes
        // unrecorded and `Down` could never find it. Stop it now, before it is forgotten, or it
        // leaks and survives teardown (issue #741).
        terminateStaleProxy(loaded)
        return TunnelCheck.Replaced(loaded.pid, loaded.port, reason)
    }

    override fun start(gatewayHost: ClusterHost): SocksProxyState = ensureRunning(gatewayHost)

    override fun isRunning(): Boolean =
        lock.withLock {
            val current = state ?: return@withLock false
            inMemoryStatus() == RecordedTunnelStatus.RUNNING && isPortAccepting(current.localPort)
        }

    override fun getState(): SocksProxyState? = lock.withLock { state }

    /**
     * Stops the recorded tunnel under [tunnelLock], so it never races another command's start or reuse.
     *
     * A workspace this process cannot write to, with no tunnel recorded in it or in memory, has
     * nothing to stop and takes no lock: the lock file could not be created there, and no start can
     * be under way in it, because a start must write its state file into the workspace. So `down` in
     * a read-only workspace still finishes.
     */
    override fun stop(): TunnelStopResult =
        when {
            !context.workingDirectory.canWrite() && !hasRecordedTunnel() -> TunnelStopResult.NotRunning
            else -> tunnelLock.withLock { lock.withLock { stopLocked() } }
        }

    /** Whether a tunnel is recorded in `.socks5-proxy-state` or known in memory. */
    private fun hasRecordedTunnel(): Boolean =
        context.workspaceFile(Constants.Vpc.SOCKS5_PROXY_STATE_FILE).exists() || lock.withLock { inMemoryRecord() != null }

    private fun stopLocked(): TunnelStopResult {
        val stateFile = context.workspaceFile(Constants.Vpc.SOCKS5_PROXY_STATE_FILE)
        // A state file that cannot be read does not mean no tunnel: one this process started is
        // still known in memory, and goes through the same verified stop.
        val recorded = readStateFile(stateFile) ?: inMemoryRecord()
        val result = recorded?.let { tunnelProcesses.stop(it) } ?: TunnelStopResult.NotRunning
        when (result) {
            // The process still runs, so its PID and port stay recorded for the next attempt.
            is TunnelStopResult.StopFailed -> Unit
            is TunnelStopResult.Stopped, TunnelStopResult.NotRunning -> {
                System.clearProperty(Constants.Proxy.PORT_PROPERTY)
                envFile.removeTunnel()
                stateFile.delete()
                forgetInMemory()
            }
        }
        return result
    }

    /**
     * The in-memory tunnel, reused when it is still to [gatewayHost] and still carries traffic
     * end-to-end; otherwise it is stopped and reported as replaced. A live ssh with an open local port
     * can still be a zombie tunnel (its SSH connection died silently), so the same probe the
     * state-file path uses decides. A tunnel that passed the probe less than
     * [ProxyConstants.REUSE_PROBE_FRESHNESS] ago is reused without probing again, because cluster
     * HTTP clients ask for the tunnel on every request.
     */
    private fun checkInMemory(
        current: SocksProxyState,
        gatewayHost: ClusterHost,
        failedProbe: TunnelId?,
    ): TunnelCheck {
        // The same identity check as the state-file path: the PID must still be this tunnel's script.
        val status = inMemoryStatus()
        val reason =
            when {
                status == RecordedTunnelStatus.GONE -> Event.Proxy.ReplaceReason.PROCESS_GONE
                status == RecordedTunnelStatus.PID_REUSED -> Event.Proxy.ReplaceReason.PID_REUSED
                current.gatewayHost.privateIp != gatewayHost.privateIp -> Event.Proxy.ReplaceReason.GATEWAY_CHANGED
                isFreshlyVerified(pid, current.localPort) -> null
                reachesGateway(current.localPort, gatewayHost, failedProbe == TunnelId(pid, current.localPort)) ->
                    null.also { markVerified(pid, current.localPort) }
                else -> Event.Proxy.ReplaceReason.UNREACHABLE
            }
        if (reason == null) {
            log.debug { "SOCKS5 proxy already running in-memory on port ${current.localPort} [PID $pid]" }
            envFile.recordTunnel(current.localPort, pid.toLong())
            return TunnelCheck.Reused(current.copy(reused = true))
        }
        log.info { "SOCKS5 proxy on port ${current.localPort} [PID $pid] is not reusable (${reason.description}); replacing it" }
        val replacedPid = pid
        inMemoryRecord()?.let { terminateStaleProxy(it) }
        forgetInMemory()
        return TunnelCheck.Replaced(replacedPid, current.localPort, reason)
    }

    /** Records that the tunnel [tunnelPid] on [port] passed the end-to-end probe just now. */
    private fun markVerified(
        tunnelPid: Int,
        port: Int,
    ) {
        lastVerified = VerifiedTunnel(tunnelPid, port, clock.instant())
    }

    /** Whether the tunnel [tunnelPid] on [port] passed the probe less than the freshness window ago. */
    private fun isFreshlyVerified(
        tunnelPid: Int,
        port: Int,
    ): Boolean =
        lastVerified?.let {
            it.pid == tunnelPid && it.port == port && Duration.between(it.at, clock.instant()) < ProxyConstants.REUSE_PROBE_FRESHNESS
        } ?: false

    /** Drops the in-memory tunnel and its probe time; the next call finds it again only through the state file. */
    private fun forgetInMemory() {
        state = null
        pid = 0
        lastVerified = null
    }

    /** The tunnel this process started or reused, as the state file would record it; null when there is none. */
    private fun inMemoryRecord(): Socks5ProxyStateFile? {
        val current = state ?: return null
        if (pid <= 0) return null
        return Socks5ProxyStateFile(
            pid = pid,
            port = current.localPort,
            controlHost = current.gatewayHost.alias,
            controlIP = current.gatewayHost.privateIp,
            clusterName = context.workingDirectory.name,
            startTime = current.startTime.toString(),
            sshConfig = context.workspaceFile(Constants.Workspace.SSH_CONFIG_FILE).absolutePath,
        )
    }

    /**
     * The recorded proxy state, or null when the file is missing or cannot be read. A file that cannot
     * be read throws an [IOException]; one that does not decode throws a `SerializationException`, which
     * is an [IllegalArgumentException].
     */
    private fun readStateFile(stateFile: File): Socks5ProxyStateFile? {
        if (!stateFile.exists()) return null
        return try {
            json.decodeFromString<Socks5ProxyStateFile>(stateFile.readText())
        } catch (e: IOException) {
            log.warn(e) { "Could not read the SOCKS5 proxy state file ${stateFile.absolutePath}" }
            null
        } catch (e: IllegalArgumentException) {
            log.warn(e) { "Could not decode the SOCKS5 proxy state file ${stateFile.absolutePath}" }
            null
        }
    }

    override fun getLocalPort(): Int =
        lock.withLock {
            state?.localPort ?: run {
                val stateFile = context.workspaceFile(Constants.Vpc.SOCKS5_PROXY_STATE_FILE)
                readStateFile(stateFile)?.port ?: 0
            }
        }

    /**
     * Starts a fresh SOCKS5 proxy `ssh` process to [gatewayHost] and verifies the tunnel is
     * reachable end-to-end before publishing its port.
     *
     * Any previously published port is cleared up front, so a failed start here never leaves a
     * stale port advertised to clients — they fall back to no-proxy rather than routing through
     * a dead tunnel. [verifyTunnelReachable] runs before the new port is published; if it cannot
     * prove the tunnel carries traffic to the control node within its retry window (or the ssh
     * process dies first), it throws and [applySystemProperties] is never reached, so the dead
     * port is never republished either. The `ssh -v` transcript is written to
     * `logs/${ProxyConstants.SOCKS5_PROXY_LOG_FILE}` and its real error is surfaced in the thrown
     * message.
     *
     * The port is chosen per attempt. Another workspace starting its own proxy at the same moment
     * can find the same port free and bind it first; ssh then dies with "cannot listen to port".
     * That one failure is retried under [RetryPolicies.createLocalPortBindRetryConfig], each attempt
     * on a freshly selected port, so concurrent clusters never collide on the local SOCKS port.
     *
     * @throws IllegalStateException if the tunnel never becomes reachable or ssh exits early
     */
    private fun startNewProxy(
        gatewayHost: ClusterHost,
        sshConfigPath: String,
        stateFile: File,
    ): SocksProxyState {
        // Clear any previously published port before starting. If this start fails (the ssh
        // process can't spawn, or we're replacing a stale proxy), cluster clients fall back to
        // NO_PROXY (direct) instead of routing through a dead tunnel port. The new port is
        // republished by applySystemProperties() only after the proxy is verified.
        System.clearProperty(Constants.Proxy.PORT_PROPERTY)
        // The same for shell-side tools: a wrapper must never route through the port of a tunnel
        // that is being replaced, so the env file records no port until the new one is verified.
        envFile.removeTunnel()
        // Nor may an in-memory reuse skip the probe on the strength of the tunnel being replaced.
        lastVerified = null

        // ProcessBuilder's redirect will NOT create parent dirs; without this, ssh's stderr is
        // silently discarded and the transcript we rely on for diagnosis would be lost.
        // workspaceDir: a `logs` link to a directory outside the workspace is refused, not written through.
        val logDir = context.workspaceDir(LOGS_DIR)
        logDir.mkdirs()
        val logFile = context.workspaceFileForWrite("$LOGS_DIR/${ProxyConstants.SOCKS5_PROXY_LOG_FILE}")

        val retry = Retry.of("socks5-proxy-start", RetryPolicies.createLocalPortBindRetryConfig())
        val launched =
            try {
                // executeCallable, not decorateSupplier: a Supplier retries only RuntimeExceptions,
                // and BindException is checked.
                retry.executeCallable { launchVerifiedProxy(gatewayHost, sshConfigPath, logFile) }
            } catch (e: BindException) {
                // Every attempt lost its port to another process. Surface it as the same tunnel
                // failure every other start error is, so callers handle one exception type.
                throw IllegalStateException(e.message, e)
            }
        val port = launched.port
        val newPid = launched.pid

        val clusterName = context.workingDirectory.name
        val fileState =
            Socks5ProxyStateFile(
                pid = newPid,
                port = port,
                controlHost = gatewayHost.alias,
                controlIP = gatewayHost.privateIp,
                clusterName = clusterName,
                startTime = Instant.now().toString(),
                sshConfig = sshConfigPath,
            )
        stateFile.writeTextAtomically(json.encodeToString(fileState))
        log.debug { "Proxy state written to ${stateFile.absolutePath}" }

        applySystemProperties(port)
        envFile.recordTunnel(port, newPid.toLong())
        confirmStillRunning(launched, gatewayHost, stateFile, logFile)

        val proxyState = buildProxyState(port, gatewayHost)
        state = proxyState
        pid = newPid
        markVerified(newPid, port)

        log.info { "SOCKS5 proxy started successfully on 127.0.0.1:$port via ${gatewayHost.alias}" }
        return proxyState
    }

    /**
     * A launched tunnel script whose tunnel was verified reachable: its local [port], its [pid], the
     * [process] itself, and where its part of the shared log begins ([transcriptStart]).
     */
    private data class LaunchedProxy(
        val port: Int,
        val pid: Int,
        val process: Process,
        val transcriptStart: Long,
    )

    /**
     * Fails the start when the tunnel of [launched] died between its verification and its record.
     *
     * The script restarts an exited ssh only when the env file records its port, so an ssh that died
     * between the probe and the record ends the script instead, and the record names a dead tunnel. The
     * script may still be running at this check, on its way to that exit, so a live script is not
     * enough: the tunnel is probed once more, as a reuse is. A tunnel that fails has its port, PID and
     * state file removed again, so nothing routes through it, and a script still running is stopped
     * with its ssh, since nothing records it any more.
     *
     * @throws IllegalStateException when the script has exited or the tunnel no longer reaches [gatewayHost]
     */
    private fun confirmStillRunning(
        launched: LaunchedProxy,
        gatewayHost: ClusterHost,
        stateFile: File,
        logFile: File,
    ) {
        val exited = !launched.process.isAlive
        if (!exited && reachesGateway(launched.port, gatewayHost)) return
        System.clearProperty(Constants.Proxy.PORT_PROPERTY)
        envFile.removeTunnel()
        stateFile.delete()
        if (exited) {
            val cause = verificationFailureMessage(logFile, launched.process.exitValue(), gatewayHost.alias, launched.transcriptStart)
            error("The SOCKS5 tunnel on port ${launched.port} exited right after it was verified. $cause")
        }
        // The script's ssh is taken first: once the script is killed, it is no longer a descendant.
        val children = launched.process.descendants().toList()
        launched.process.destroyForcibly()
        children.forEach { it.destroyForcibly() }
        val cause = verificationFailureMessage(logFile, exitCode = null, gatewayHost.alias, launched.transcriptStart)
        error("The SOCKS5 tunnel on port ${launched.port} stopped carrying traffic right after it was verified. $cause")
    }

    /**
     * One start attempt: selects a port, launches `ssh -D` on it, and verifies the tunnel.
     *
     * A failed attempt's process is destroyed, since nothing will ever record its PID and `down`
     * could never find it. When ssh died because its port was already bound by another process, the
     * failure is thrown as a [BindException] so the caller's retry selects a new port; every other
     * failure keeps its [IllegalStateException] and is not retried.
     */
    private fun launchVerifiedProxy(
        gatewayHost: ClusterHost,
        sshConfigPath: String,
        logFile: File,
    ): LaunchedProxy {
        val port = portSelector.select()
        log.info { "Starting SOCKS5 proxy to ${gatewayHost.alias} (${gatewayHost.privateIp}) on port $port" }
        // A workspace from before the tunnel script, or one whose bin/ was cleaned, may not have it yet.
        toolWrappers.install(context.workingDirectory)
        // The log keeps every launch; only what this one writes, from here on, explains its failure.
        val transcriptStart = logFile.length()
        logFile.appendText(
            "${utcSeconds(clock.instant())} easy-db-lab: launching the SOCKS5 tunnel on port $port to ${gatewayHost.alias}\n",
        )
        val process = processLauncher.launch(buildTunnelCommand(port, sshConfigPath, logFile, gatewayHost.alias), logFile)

        val newPid = process.pid().toInt()
        log.info { "SOCKS5 tunnel process started [PID $newPid]" }

        try {
            verifyTunnelReachable(process, port, gatewayHost, logFile, transcriptStart)
        } catch (e: IllegalStateException) {
            val sshExited = !process.isAlive
            // The script's ssh is taken first: once the script is killed, it is no longer a descendant.
            val children = process.descendants().toList()
            process.destroyForcibly()
            children.forEach { it.destroyForcibly() }
            if (sshExited && isLocalPortBindFailure(readTranscript(logFile, transcriptStart))) {
                log.info { "SOCKS5 proxy port $port was taken by another process; selecting another port" }
                throw BindException(e.message)
            }
            throw e
        }
        return LaunchedProxy(port, newPid, process, transcriptStart)
    }

    /**
     * Builds the command line that starts the workspace's `edl-socks-tunnel` for the dynamic SOCKS5
     * forward on [port] to [alias]. The script runs `ssh -v -o ExitOnForwardFailure=yes -N -D 127.0.0.1:<port>`, and
     * starts it again on the same port when it exits after the tunnel was verified, so a dropped
     * connection reconnects with no CLI command. It appends everything it and its ssh write to
     * [logFile]. `nohup` keeps the tunnel alive when the terminal that started it closes.
     *
     * The script is run by [Constants.ToolWrappers.TUNNEL_SHELL] rather than exec'd. macOS scans the
     * first exec of a new or rewritten executable (Gatekeeper and XProtect), which took about 4s after
     * an upgrade rewrote the script, longer than a direct tunnel's verify window; a shell reads the
     * script as data, so nothing waits on that scan. The OS reports the same arguments either way: the
     * shell as the command, then the script path and its arguments.
     *
     * Internal (not private) purely so a test can assert the command dials the gateway's recorded
     * [alias] (never a hardcoded host), without spawning the script.
     */
    internal fun buildTunnelCommand(
        port: Int,
        sshConfigPath: String,
        logFile: File,
        alias: String,
    ): List<String> =
        listOf(
            "nohup",
            Constants.ToolWrappers.TUNNEL_SHELL,
            File(context.workspaceFile(Constants.ToolWrappers.DIRECTORY), Constants.ToolWrappers.TUNNEL_SCRIPT).absolutePath,
            "$port",
            sshConfigPath,
            "${ProxyConstants.TUNNEL_RESTART_BACKOFF_SECONDS}",
            logFile.absolutePath,
            alias,
        )

    private fun applySystemProperties(port: Int) {
        // Publish ONLY the port under our private property. Never set socksProxyHost/socksProxyPort:
        // those make java.net tunnel every socket (including the AWS SDK / S3), which is wrong — AWS
        // public endpoints must be reached directly. Cluster clients read this port and opt in.
        System.setProperty(Constants.Proxy.PORT_PROPERTY, "$port")
        log.debug { "Published SOCKS5 proxy port $port via ${Constants.Proxy.PORT_PROPERTY} (global socksProxyHost left unset)" }
    }

    /**
     * Why the recorded tunnel [loaded] cannot be reused for [gatewayHost]; null when it can. A recorded
     * PID counts as the tunnel only when [TunnelProcessControl.status] proves it is the recorded script:
     * a PID no process holds is [Event.Proxy.ReplaceReason.PROCESS_GONE], and one the OS gave to another
     * program is [Event.Proxy.ReplaceReason.PID_REUSED].
     */
    private fun staleReason(
        loaded: Socks5ProxyStateFile,
        gatewayHost: ClusterHost,
        sshConfigPath: String,
        failedProbe: TunnelId?,
    ): Event.Proxy.ReplaceReason? =
        when (tunnelProcesses.status(loaded)) {
            RecordedTunnelStatus.GONE -> Event.Proxy.ReplaceReason.PROCESS_GONE
            RecordedTunnelStatus.PID_REUSED -> Event.Proxy.ReplaceReason.PID_REUSED
            RecordedTunnelStatus.RUNNING -> liveTunnelStaleReason(loaded, gatewayHost, sshConfigPath, failedProbe)
        }

    /**
     * Why the recorded tunnel [loaded], whose script still runs, cannot be reused; null when it can.
     * When [loaded] is the [failedProbe], that probe counts as its first attempt.
     */
    private fun liveTunnelStaleReason(
        loaded: Socks5ProxyStateFile,
        gatewayHost: ClusterHost,
        sshConfigPath: String,
        failedProbe: TunnelId?,
    ): Event.Proxy.ReplaceReason? =
        when {
            loaded.sshConfig != sshConfigPath -> Event.Proxy.ReplaceReason.SSH_CONFIG_CHANGED
            loaded.controlIP != gatewayHost.privateIp -> Event.Proxy.ReplaceReason.GATEWAY_CHANGED
            !reachesGateway(loaded.port, gatewayHost, failedProbe == TunnelId(loaded.pid, loaded.port)) ->
                Event.Proxy.ReplaceReason.UNREACHABLE
            else -> null
        }

    /**
     * Whether the tunnel on [port], whose script still runs, still carries traffic to [gatewayHost]'s
     * `sshd`, by [reuseProbe]. It gets [ProxyConstants.REUSE_TUNNEL_VERIFY_ATTEMPTS] tries, [reuseVerifyDelay]
     * apart, before it is judged dead: a tunnel that is up answers at once, but on a loaded machine a
     * probe can miss against a working tunnel, and replacing it cuts off every request in flight through
     * it (issue #1368). When [firstAttemptFailed], the lock-free check already made the first try and it
     * failed, so only the rest are made.
     */
    private fun reachesGateway(
        port: Int,
        gatewayHost: ClusterHost,
        firstAttemptFailed: Boolean = false,
    ): Boolean =
        pollUntil(
            operationName = "socks5-proxy-reuse-probe",
            maxAttempts = ProxyConstants.REUSE_TUNNEL_VERIFY_ATTEMPTS - if (firstAttemptFailed) 1 else 0,
            interval = reuseVerifyDelay,
            done = { reachable: Boolean -> reachable },
        ) { reuseProbe.isReachable(port, gatewayHost.privateIp, SSH_PORT) }

    /**
     * Ends a superseded proxy `ssh` process so it does not leak.
     *
     * Called when a recorded proxy is being replaced rather than reused (e.g. a zombie tunnel:
     * PID alive but its `-D` port stopped accepting). Once [startNewProxy] overwrites the state
     * file, [stale] is the last record of that process — `Down` reads only the current state
     * file, so an un-stopped stale tunnel survives even `easy-db-lab down` (issue #741).
     *
     * The PID is signaled only when it is still that tunnel, by the same check `stop()` uses
     * ([TunnelProcessControl]): the OS may have given a dead tunnel's PID to another program.
     * Stopping it never blocks starting its replacement: a tunnel that will not end is logged and
     * reported with [Event.Proxy.SupersededTunnelStopFailed], which names the PID to kill.
     *
     * Internal (not private) purely so a test can drive it without exercising the whole
     * [ensureRunning] state-file path.
     */
    internal fun terminateStaleProxy(stale: Socks5ProxyStateFile) {
        when (val result = tunnelProcesses.stop(stale)) {
            is TunnelStopResult.Stopped -> log.info { "Terminated superseded SOCKS5 proxy process [PID ${result.pid}]" }
            TunnelStopResult.NotRunning -> log.debug { "Superseded SOCKS5 proxy [PID ${stale.pid}] is no longer running" }
            is TunnelStopResult.StopFailed -> {
                log.warn { "Superseded SOCKS5 proxy process [PID ${result.pid}] did not stop" }
                eventBus.emit(Event.Proxy.SupersededTunnelStopFailed(pid = result.pid, port = stale.port))
            }
        }
    }

    /** What the PID of the in-memory tunnel is now, by [TunnelProcessControl.status]; GONE when there is none. */
    private fun inMemoryStatus(): RecordedTunnelStatus = inMemoryRecord()?.let { tunnelProcesses.status(it) } ?: RecordedTunnelStatus.GONE

    private fun isPortAccepting(port: Int): Boolean =
        try {
            java.net.Socket().use { socket ->
                socket.connect(InetSocketAddress(Constants.Proxy.TUNNEL_LISTEN_ADDRESS, port), VERIFY_CONNECT_TIMEOUT_MS)
            }
            true
        } catch (_: IOException) {
            // Refused, unreachable, or timed out (SocketTimeoutException): nothing is accepting.
            false
        }

    /**
     * Verifies the tunnel is reachable end-to-end in up to [verifyAttempts] probes, [verifyDelay] apart,
     * bailing out the instant the ssh [process] dies rather than polling a corpse for the full
     * window.
     *
     * Success requires the [reachabilityProbe] to confirm an actual SOCKS5 round-trip to
     * [gatewayHost]'s private IP on [SSH_PORT], not merely that the local `-D` listener opened — the listener
     * opens even when the remote side is dead. Fails fast by design: the caller must surface the
     * failure so the invoking command aborts rather than proceeding against a dead tunnel.
     *
     * Internal (not private) purely so the loop's decisions — liveness-first, probe as the success
     * condition, timeout, and exit-code reporting — can be driven directly in tests with a mock
     * [Process] and a mock probe, without spawning a real ssh process.
     *
     * @param transcriptStart where this launch's part of [logFile] begins
     * @throws IllegalStateException if ssh exits early or the tunnel never becomes reachable
     */
    internal fun verifyTunnelReachable(
        process: Process,
        port: Int,
        gatewayHost: ClusterHost,
        logFile: File,
        transcriptStart: Long = 0,
    ) {
        // Each probe can run to its own timeout, so the wait is measured, never derived from the delay.
        val started = clock.instant()
        val attempts = verifyAttempts()
        repeat(attempts) { attempt ->
            // A dead ssh (e.g. a changed host key kills it in ~50ms) will never open the tunnel;
            // stop immediately instead of waiting out the remaining attempts.
            if (!process.isAlive) {
                throw IllegalStateException(verificationFailureMessage(logFile, process.exitValue(), gatewayHost.alias, transcriptStart))
            }
            if (reachabilityProbe.isReachable(port, gatewayHost.privateIp, SSH_PORT)) {
                log.debug { "SOCKS5 tunnel reachable end-to-end on port $port (attempt ${attempt + 1})" }
                return
            }
            log.debug { "SOCKS5 tunnel not reachable yet (attempt ${attempt + 1}/$attempts)" }
            if (attempt < attempts - 1) {
                Thread.sleep(verifyDelay.toMillis())
            }
        }
        val message =
            when {
                process.isAlive -> {
                    val waited = Duration.between(started, clock.instant())
                    verificationFailureMessage(logFile, exitCode = null, gatewayHost.alias, transcriptStart, stalledFor = waited)
                }
                else -> verificationFailureMessage(logFile, process.exitValue(), gatewayHost.alias, transcriptStart)
            }
        throw IllegalStateException(message)
    }

    /**
     * Builds the failure message for a proxy that never came up, naming the SOCKS proxy as the
     * failing component, citing the ssh exit code when it died, and surfacing the real ssh error
     * pulled from [logFile] after [transcriptStart] (debug chatter stripped) plus the full transcript path.
     *
     * An ssh still alive at the end of the verify window prints no error of its own while it is still
     * connecting to [gatewayAlias]. Given [stalledFor], how long the verify loop waited on it, its
     * [SshConnectStage] then names the host, the address, the port and that wait, followed by the
     * route's [connectFailureHint].
     *
     * Internal (not private) purely so the message construction — that the real, un-prefixed ssh
     * error is surfaced while `debug*:` chatter is dropped — can be driven directly in tests with a
     * synthetic transcript, without spawning a real ssh process against a refused port.
     */
    internal fun verificationFailureMessage(
        logFile: File,
        exitCode: Int?,
        gatewayAlias: String,
        transcriptStart: Long = 0,
        stalledFor: Duration? = null,
    ): String {
        val exitInfo = exitCode?.let { " (ssh exited with code $it)" } ?: ""
        val transcript = readTranscript(logFile, transcriptStart)
        val errors = stripSshDebugNoise(transcript, SSH_ERROR_TAIL_LINES)
        // A dead ssh printed its own error; only a live one can be stuck before its connection.
        val stalledConnect = stalledFor?.let { SshConnectStage.of(transcript).failureSentence(gatewayAlias, it) }
        return buildString {
            append("SOCKS5 proxy failed to establish a working tunnel$exitInfo. ")
            stalledConnect?.let { sentence ->
                append("$sentence ")
                connectFailureHintOrNone()?.let { append("$it ") }
            }
            append("See ${logFile.absolutePath} for the full ssh -v transcript.")
            if (errors.isNotEmpty()) {
                append("\nssh reported:\n")
                append(errors.joinToString("\n"))
            }
        }
    }

    /**
     * The route's [connectFailureHint], or none when looking it up fails (for example, a cluster
     * state that does not parse). The hint only adds to a failure: a lookup that throws must neither
     * replace that failure nor get past the launch's catch, which stops the tunnel script and its ssh.
     */
    private fun connectFailureHintOrNone(): String? =
        runCatching { connectFailureHint() }
            .onFailure { log.debug(it) { "Could not look up the SOCKS tunnel connect hint; reporting the failure without it" } }
            .getOrNull()

    /** The lines of [logFile] after its first [from] bytes: what one launch wrote to the shared log. */
    private fun readTranscript(
        logFile: File,
        from: Long,
    ): List<String> =
        try {
            RandomAccessFile(logFile, "r").use { file ->
                file.seek(from.coerceAtMost(file.length()))
                ByteArray((file.length() - file.filePointer).toInt())
                    .also { file.readFully(it) }
                    .toString(Charsets.UTF_8)
                    .lines()
            }
        } catch (e: IOException) {
            log.debug(e) { "Could not read ssh transcript from ${logFile.absolutePath}" }
            emptyList()
        }

    private fun buildProxyState(
        port: Int,
        gatewayHost: ClusterHost,
    ): SocksProxyState =
        SocksProxyState(
            localPort = port,
            gatewayHost = gatewayHost,
            startTime = Instant.now(),
        )
}
