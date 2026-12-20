package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.resolveInWorkspace
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilWithin
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * The critical section of a workspace's SOCKS tunnel: check the recorded tunnel, reuse it or start a
 * new one, and record it, or stop it. [ProcessSocksProxyService] runs each of these under it, so two
 * easy-db-lab commands in one workspace never start two tunnels or stop each other's (issue #1367).
 */
interface TunnelLock {
    /**
     * Runs [block] while no other holder of this lock, in this process or another, runs.
     *
     * @throws TunnelLockTimeoutException when the lock was not free within the wait bound
     */
    fun <T> withLock(block: () -> T): T
}

/**
 * A command waited longer than its bound, [waited], for another command in the workspace to finish
 * starting or stopping the SOCKS5 tunnel under [lockFile]. Its own type, so a caller can tell a busy
 * workspace from a tunnel that failed; it is an [IllegalStateException], as every other tunnel
 * failure is, and the command's failure report shows its message, which says what to do.
 */
class TunnelLockTimeoutException(
    val lockFile: File,
    val waited: Duration,
) : IllegalStateException(
        "Another easy-db-lab command in this workspace has been starting or stopping the SOCKS5 tunnel " +
            "for more than ${waited.toSeconds()}s (lock ${lockFile.absolutePath}). " +
            "Wait for it to finish, or stop it, then run this command again.",
    )

/**
 * The production [TunnelLock]: an exclusive OS lock on the workspace's
 * `Constants.Proxy.TUNNEL_LOCK_FILE`, so it holds across processes. The OS drops the lock when its
 * holder exits, so a killed command never leaves the workspace locked. The lock file is opened with
 * [openWorkspaceLockFile], which never follows a link at its name, and only inside [withLock], so
 * building the lock (every Koin graph does) touches nothing.
 *
 * A JVM cannot take a second lock on a file it holds already, so the threads of one process first
 * take turns on one [ReentrantLock] per lock file. Its key is the workspace's real path, so two
 * instances that reach one workspace through different paths (a link in a parent, macOS `/tmp` and
 * `/private/tmp`) share it. Both waits together end after [waitTimeout], and the lock file is tried
 * every [pollInterval] until then. A holder must not call [withLock] again; a thread that does fails
 * at once.
 *
 * @param workspace the cluster workspace that holds the tunnel lock file
 * @param waitTimeout how long a command waits for another to finish its start or stop
 * @param pollInterval how often the lock file is tried while another process holds it
 * @param onWait called once per [withLock] when the lock is not free at once, so a waiting command
 *   says why it is quiet; it prints [WAIT_NOTICE] to stderr, so a command's machine-readable stdout
 *   (`--json`) is unchanged by the wait
 */
class WorkspaceTunnelLock(
    private val workspace: File,
    private val waitTimeout: Duration = ProxyConstants.TUNNEL_LOCK_WAIT,
    private val pollInterval: Duration = Duration.ofMillis(ProxyConstants.TUNNEL_LOCK_POLL_INTERVAL_MS),
    private val onWait: () -> Unit = { System.err.println(WAIT_NOTICE) },
) : TunnelLock {
    override fun <T> withLock(block: () -> T): T {
        val deadline = System.nanoTime() + waitTimeout.toNanos()
        val lockFile = resolveInWorkspace(workspace, Constants.Proxy.TUNNEL_LOCK_FILE)
        val local =
            localLocks.computeIfAbsent(
                workspace.toPath().toRealPath().resolve(Constants.Proxy.TUNNEL_LOCK_FILE),
            ) { ReentrantLock() }
        check(!local.isHeldByCurrentThread) { "This thread already holds the SOCKS5 tunnel lock ${lockFile.absolutePath}" }
        val notice = lazy(LazyThreadSafetyMode.NONE) { onWait() }
        val gotLocal = local.tryLock() || notice.value.let { local.tryLock(remaining(deadline).toNanos(), TimeUnit.NANOSECONDS) }
        if (!gotLocal) throw TunnelLockTimeoutException(lockFile, waitTimeout)
        try {
            return openWorkspaceLockFile(workspace, Constants.Proxy.TUNNEL_LOCK_FILE).use { channel ->
                val fileLock = channel.tryLock() ?: notice.value.let { acquire(channel, lockFile, remaining(deadline)) }
                fileLock.use { block() }
            }
        } finally {
            local.unlock()
        }
    }

    /** The time left until [deadline], a [System.nanoTime] value; zero once it has passed. */
    private fun remaining(deadline: Long): Duration = Duration.ofNanos((deadline - System.nanoTime()).coerceAtLeast(0))

    /** The lock on [channel] to [lockFile] once no other process holds it, polled for at most [remaining]. */
    private fun acquire(
        channel: FileChannel,
        lockFile: File,
        remaining: Duration,
    ): FileLock =
        pollUntilWithin<FileLock?>(
            "socks-tunnel-lock",
            remaining,
            pollInterval,
            // An I/O failure on the lock file will not pass by waiting.
            isTransient = { false },
            done = { it != null },
        ) { channel.tryLock() } ?: throw TunnelLockTimeoutException(lockFile, waitTimeout)

    companion object {
        /** The line a command prints to stderr, once, when it has to wait for another command's start or stop. */
        const val WAIT_NOTICE = "Waiting for another easy-db-lab command in this workspace to finish with the SOCKS5 tunnel..."

        /** One lock per lock file, keyed by its real path, for the threads of this JVM. */
        private val localLocks = ConcurrentHashMap<Path, ReentrantLock>()
    }
}
