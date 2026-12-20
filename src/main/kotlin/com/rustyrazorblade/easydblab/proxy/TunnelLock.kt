package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.kernel.retry.pollUntilWithin
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Path
import java.nio.file.StandardOpenOption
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
     * @throws IllegalStateException when the lock was not free within the wait bound
     */
    fun <T> withLock(block: () -> T): T
}

/**
 * The production [TunnelLock]: an exclusive OS lock on the workspace's [lockFile]
 * (`Constants.Proxy.TUNNEL_LOCK_FILE`), so it holds across processes. The OS drops the lock when its
 * holder exits, so a killed command never leaves the workspace locked.
 *
 * A JVM cannot take a second lock on a file it holds already, so the threads of one process first
 * take turns on one [ReentrantLock] per lock file. Both waits together end after [waitTimeout], and
 * the lock file is tried every [pollInterval] until then. A holder must not call [withLock] again.
 *
 * @param lockFile the workspace's tunnel lock file, resolved through `Context.workspaceFile`
 * @param waitTimeout how long a command waits for another to finish its start or stop
 * @param pollInterval how often the lock file is tried while another process holds it
 */
class WorkspaceTunnelLock(
    private val lockFile: File,
    private val waitTimeout: Duration = Duration.ofSeconds(ProxyConstants.TUNNEL_LOCK_WAIT_SECONDS),
    private val pollInterval: Duration = Duration.ofMillis(ProxyConstants.TUNNEL_LOCK_POLL_INTERVAL_MS),
) : TunnelLock {
    override fun <T> withLock(block: () -> T): T {
        val deadline = System.nanoTime() + waitTimeout.toNanos()
        val local = localLocks.computeIfAbsent(lockFile.toPath().toAbsolutePath().normalize()) { ReentrantLock() }
        if (!local.tryLock(waitTimeout.toNanos(), TimeUnit.NANOSECONDS)) throw timedOut()
        try {
            return FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                acquire(channel, Duration.ofNanos((deadline - System.nanoTime()).coerceAtLeast(0))).use { block() }
            }
        } finally {
            local.unlock()
        }
    }

    /** The lock on [channel] once no other process holds it, polled for at most [remaining]. */
    private fun acquire(
        channel: FileChannel,
        remaining: Duration,
    ): FileLock =
        pollUntilWithin<FileLock?>(
            "socks-tunnel-lock",
            remaining,
            pollInterval,
            // An I/O failure on the lock file will not pass by waiting.
            isTransient = { false },
            done = { it != null },
        ) { channel.tryLock() } ?: throw timedOut()

    private fun timedOut() =
        IllegalStateException(
            "Another easy-db-lab command in this workspace has been starting or stopping the SOCKS5 tunnel " +
                "for more than ${waitTimeout.toSeconds()}s (lock ${lockFile.absolutePath}). " +
                "Wait for it to finish, or stop it, then run this command again.",
        )

    private companion object {
        /** One lock per lock file, for the threads of this JVM. */
        val localLocks = ConcurrentHashMap<Path, ReentrantLock>()
    }
}
