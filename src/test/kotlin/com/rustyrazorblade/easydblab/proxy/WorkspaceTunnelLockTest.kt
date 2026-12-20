package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The in-process side of [WorkspaceTunnelLock]: threads of one JVM, each with its own instance on
 * the same workspace, take turns on the lock file (a JVM cannot lock one file twice, so without the
 * per-file in-JVM lock the second gets an `OverlappingFileLockException`), also when one reaches it
 * through a linked parent directory, a thread that waits past
 * its bound fails naming the lock, a waiter says once that it waits, a holder that asks again fails at once, and a link at the lock
 * file's name is never followed.
 */
internal class WorkspaceTunnelLockTest {
    @TempDir
    lateinit var workspace: File

    @TempDir
    lateinit var outside: File

    private val threads: ExecutorService = Executors.newFixedThreadPool(2)

    @AfterEach
    fun stopThreads() {
        threads.shutdownNow()
    }

    /** How many times a waiter announced its wait. */
    private val notices = AtomicInteger()

    private val lockFile: File get() = File(workspace, Constants.Proxy.TUNNEL_LOCK_FILE)

    /** Holds the lock on its own thread with its own instance until [release] counts down. */
    private inner class Holder {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = AtomicBoolean(false)
        val result: CompletableFuture<Unit> =
            CompletableFuture.supplyAsync(
                {
                    WorkspaceTunnelLock(workspace).withLock {
                        entered.countDown()
                        release.await(LIMIT.seconds, TimeUnit.SECONDS)
                        done.set(true)
                    }
                },
                threads,
            )

        init {
            assertThat(entered.await(LIMIT.seconds, TimeUnit.SECONDS)).withFailMessage("the holder never got the lock").isTrue()
        }
    }

    @Test
    fun `a second thread with its own instance waits for the holder, then runs`() {
        val holder = Holder()
        val waiterThread = CompletableFuture<Thread>()
        val waiter =
            CompletableFuture.supplyAsync(
                {
                    waiterThread.complete(Thread.currentThread())
                    WorkspaceTunnelLock(workspace, onWait = { notices.incrementAndGet() }).withLock { holder.done.get() }
                },
                threads,
            )
        val thread = waiterThread.get(LIMIT.seconds, TimeUnit.SECONDS)
        // A timed wait in withLock: it is blocked behind the holder.
        pollUntilOrThrow("the waiter to block", LIMIT, POLL, done = { it }) { thread.state == Thread.State.TIMED_WAITING }

        holder.release.countDown()

        assertThat(waiter.get(LIMIT.seconds, TimeUnit.SECONDS)).withFailMessage("the waiter ran while the holder held").isTrue()
        assertThat(notices.get()).isEqualTo(1)
        holder.result.get(LIMIT.seconds, TimeUnit.SECONDS)
    }

    @Test
    fun `a second thread that reaches the workspace through a linked parent waits for the holder, then runs`() {
        val linkedParent = Files.createSymbolicLink(File(outside, "linked-parent").toPath(), workspace.parentFile.toPath())
        val linkedWorkspace = linkedParent.resolve(workspace.name).toFile()
        val holder = Holder()
        val waiterThread = CompletableFuture<Thread>()
        val waiter =
            CompletableFuture.supplyAsync(
                {
                    waiterThread.complete(Thread.currentThread())
                    WorkspaceTunnelLock(linkedWorkspace, onWait = { notices.incrementAndGet() }).withLock { holder.done.get() }
                },
                threads,
            )
        val thread = waiterThread.get(LIMIT.seconds, TimeUnit.SECONDS)
        // A waiter keyed on its own path takes a second in-JVM lock and fails at once in the file lock.
        pollUntilOrThrow("the waiter to block or end", LIMIT, POLL, done = { it }) {
            waiter.isDone || thread.state == Thread.State.TIMED_WAITING
        }
        assertThat(waiter).withFailMessage("the waiter did not wait for the holder: %s", waiter).isNotDone()

        holder.release.countDown()

        assertThat(waiter.get(LIMIT.seconds, TimeUnit.SECONDS)).withFailMessage("the waiter ran while the holder held").isTrue()
        assertThat(notices.get()).isEqualTo(1)
        holder.result.get(LIMIT.seconds, TimeUnit.SECONDS)
    }

    @Test
    fun `a second thread that waits past its bound fails and names the lock file`() {
        val holder = Holder()

        assertThatThrownBy { WorkspaceTunnelLock(workspace, SHORT_WAIT, onWait = { notices.incrementAndGet() }).withLock { } }
            .isInstanceOf(TunnelLockTimeoutException::class.java)
            .hasMessageContaining("starting or stopping the SOCKS5 tunnel")
            .hasMessageContaining(lockFile.absolutePath)
        assertThat(notices.get()).isEqualTo(1)

        holder.release.countDown()
        holder.result.get(LIMIT.seconds, TimeUnit.SECONDS)
    }

    @Test
    fun `a holder that takes the lock again, through any instance, fails at once and names the lock file`() {
        val lock = WorkspaceTunnelLock(workspace)

        assertThatThrownBy { lock.withLock { WorkspaceTunnelLock(workspace).withLock { } } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("already holds")
            .hasMessageContaining(lockFile.absolutePath)
        assertThat(lock.withLock { true }).withFailMessage("the lock was left held").isTrue()
    }

    @Test
    fun `a link at the lock file's name is replaced, and its target is never created`() {
        val target = File(outside, "planted")
        Files.createSymbolicLink(lockFile.toPath(), target.toPath())

        assertThat(WorkspaceTunnelLock(workspace, onWait = { notices.incrementAndGet() }).withLock { true }).isTrue()

        assertThat(notices.get()).withFailMessage("a free lock announced a wait").isZero()
        assertThat(target).doesNotExist()
        assertThat(Files.isSymbolicLink(lockFile.toPath())).isFalse()
        assertThat(lockFile).isFile()
    }

    private companion object {
        val LIMIT: Duration = Duration.ofSeconds(30)
        val POLL: Duration = Duration.ofMillis(10)
        val SHORT_WAIT: Duration = Duration.ofMillis(200)
    }
}
