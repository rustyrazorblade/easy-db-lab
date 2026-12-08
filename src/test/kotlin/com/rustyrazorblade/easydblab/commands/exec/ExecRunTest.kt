package com.rustyrazorblade.easydblab.commands.exec

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.exceptions.RemoteCommandFailedException
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmForwardNotReadyException
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.ssh.Response
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException
import java.rmi.ServerException

/**
 * Tests the systemd-run command line `exec run` sends to each host. The remote operations are
 * mocked because `systemd-run` exists only on the node; the command string is what can be wrong.
 */
class ExecRunTest : BaseKoinTest() {
    private val mockClusterStateManager: ClusterStateManager = mock()
    private val mockRemoteOps: RemoteOperationsService = mock()

    private val dbHosts =
        listOf("db0", "db1").mapIndexed { index, alias ->
            ClusterHost(
                publicIp = "54.1.2.${index + 1}",
                privateIp = "10.0.1.${index + 1}",
                alias = alias,
                availabilityZone = "us-west-2a",
                instanceId = "i-$alias",
            )
        }

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<ClusterStateManager> { mockClusterStateManager }
                single<RemoteOperationsService> { mockRemoteOps }
                single { HostOperationsService(mockClusterStateManager) }
            },
        )

    @BeforeEach
    fun setupState() {
        whenever(mockClusterStateManager.load()).thenReturn(
            ClusterState(
                name = "test-cluster",
                initConfig = InitConfig(target = AwsInitConfig()),
                target = TestProfiles.awsTarget(),
                hosts = mapOf(ServerType.Database to dbHosts),
            ),
        )
        whenever(mockRemoteOps.executeRemotely(any(), any(), any(), any())).thenReturn(Response(""))
    }

    private fun run(
        vararg command: String,
        configure: ExecRun.() -> Unit = {},
    ): List<String> {
        ExecRun()
            .apply {
                this.command = command.toList()
                configure()
            }.execute()
        val captor = argumentCaptor<String>()
        verify(mockRemoteOps, atLeastOnce()).executeRemotely(any(), captor.capture(), any(), any())
        return captor.allValues.filter { it.contains("systemd-run") }
    }

    @Test
    fun `a quoted command with arguments runs through a shell under a unit name with no quote in it`() {
        val sent = run("uname -n; uptime")

        assertThat(sent).hasSize(2)
        assertThat(sent).allSatisfy {
            assertThat(it).matches("""sudo systemd-run --unit=edl-exec-uname-\d+ --wait -- bash -c 'uname -n; uptime'""")
        }
    }

    @Test
    fun `a named run passes the whole command line to a shell, not as one executable name`() {
        val sent = run("uname -a") { unitNameOverride = "qa-uname" }

        assertThat(sent).allSatisfy {
            assertThat(it).isEqualTo("sudo systemd-run --unit=edl-exec-qa-uname --wait -- bash -c 'uname -a'")
        }
    }

    @Test
    fun `separate words keep their boundaries inside the shell command`() {
        val sent = run("grep", "a b", "/etc/hosts") { hosts.hostList = "db0" }

        assertThat(sent.single())
            .matches("""sudo systemd-run --unit=edl-exec-grep-\d+ --wait -- bash -c 'grep '\\''a b'\\'' /etc/hosts'""")
    }

    @Test
    fun `a unit name keeps only the characters systemd allows`() {
        val sent = run("uptime") { unitNameOverride = "my tool's run" }

        assertThat(sent).allSatisfy { assertThat(it).startsWith("sudo systemd-run --unit=edl-exec-my-tool-s-run --wait") }
    }

    @Test
    fun `a background run starts the unit without waiting`() {
        val sent = run("sleep 300") { background = true }

        assertThat(sent).allSatisfy {
            assertThat(it).matches("""sudo systemd-run --unit=edl-exec-sleep-\d+ -- bash -c 'sleep 300'""")
        }
    }

    @Test
    fun `a run that fails on one host still runs on the others, reports the failure, and fails the command`() {
        doAnswer { throw IOException("Remote command failed (1)", ServerException("1")) }
            .whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), any(), any(), any())

        assertThatThrownBy { ExecRun().apply { command = listOf("false") }.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("db0")

        verify(mockRemoteOps, atLeastOnce()).executeRemotely(eq(dbHosts[1].toHost()), any(), any(), any())
        val output = (getKoin().get<OutputHandler>() as BufferedOutputHandler).messages.joinToString("\n")
        assertThat(output).contains("db0: command failed: Remote command failed (1)")
    }

    @Test
    fun `a host whose SSM forward is not ready is reported as a host failure`() {
        doAnswer { throw SsmForwardNotReadyException("i-0abc", "plugin said no", "Forward not ready.") }
            .whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), any(), any(), any())

        assertThatThrownBy { ExecRun().apply { command = listOf("false") }.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("db0")
    }

    @Test
    fun `a host the ssm route refuses is reported as a host failure`() {
        doAnswer { throw IllegalArgumentException("host has no instance ID") }
            .whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), any(), any(), any())

        assertThatThrownBy { ExecRun().apply { command = listOf("false") }.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("db0")
    }

    @Test
    fun `a failure that the SSH layer does not report propagates instead of being reported as a host failure`() {
        whenever(mockRemoteOps.executeRemotely(eq(dbHosts[0].toHost()), any(), any(), any()))
            .thenThrow(IllegalStateException("bug in the caller"))

        assertThatThrownBy { ExecRun().apply { command = listOf("false") }.execute() }
            .isInstanceOf(IllegalStateException::class.java)
    }

    /**
     * `systemd-run --wait` exits non-zero when the unit fails, and the unit's own output is only in
     * the journal, so a failed run still prints it: that output is the reason the run failed.
     */
    @Test
    fun `a failed foreground run prints the unit's journal before reporting the failure`() {
        doAnswer { throw IOException("Remote command failed (3)") }
            .whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), argThat { contains("systemd-run") }, any(), any())
        whenever(mockRemoteOps.executeRemotely(eq(dbHosts[0].toHost()), argThat { contains("journalctl") }, any(), any()))
            .thenReturn(Response("cat: /missing: No such file or directory"))

        assertThatThrownBy {
            ExecRun()
                .apply {
                    command = listOf("cat /missing")
                    unitNameOverride = "qa-cat"
                    hosts.hostList = "db0"
                }.execute()
        }.isInstanceOf(CommandFailedException::class.java)

        val sent = argumentCaptor<String>()
        verify(mockRemoteOps, atLeastOnce()).executeRemotely(eq(dbHosts[0].toHost()), sent.capture(), any(), any())
        assertThat(sent.allValues).contains("sudo journalctl --unit=edl-exec-qa-cat --no-pager --output=cat")
        val events = (getKoin().get<OutputHandler>() as BufferedOutputHandler).messages.joinToString("\n")
        assertThat(events).contains("db0: command failed: Remote command failed (3)")
    }

    /**
     * Ctrl-C signals only the SSH session's processes; the unit runs under systemd, so it keeps
     * running unless the interrupted run stops it. The stop's own SSH call must run with the
     * interrupt flag clear, and the interrupt must still end the command.
     */
    @Test
    fun `an interrupted foreground run stops its unit, then passes the interrupt on`() {
        // As the SSH layer leaves it: the thread still interrupted when the exception arrives.
        doAnswer {
            Thread.currentThread().interrupt()
            throw InterruptedException("Ctrl-C")
        }.whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), argThat { contains("systemd-run") }, any(), any())
        val stopRanInterrupted = mutableListOf<Boolean>()
        doAnswer {
            stopRanInterrupted += Thread.currentThread().isInterrupted
            Response("")
        }.whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), argThat { contains("systemctl stop") }, any(), any())

        val thrown =
            runCatching {
                ExecRun()
                    .apply {
                        command = listOf("sleep 120")
                        unitNameOverride = "qa-sleep"
                        hosts.hostList = "db0"
                    }.execute()
            }.exceptionOrNull()
        val flagAfter = Thread.interrupted()

        assertThat(thrown).isInstanceOf(InterruptedException::class.java)
        assertThat(stopRanInterrupted).containsExactly(false)
        assertThat(flagAfter).describedAs("interrupt flag restored after the stop").isTrue()
        val sent = argumentCaptor<String>()
        verify(mockRemoteOps, atLeastOnce()).executeRemotely(eq(dbHosts[0].toHost()), sent.capture(), any(), any())
        assertThat(sent.allValues)
            .contains(
                "out=\$(sudo systemctl stop edl-exec-qa-sleep 2>&1) || ! systemctl is-active --quiet edl-exec-qa-sleep" +
                    " || { echo \"\$out\" >&2; false; }",
            ).noneMatch { it.contains("journalctl") }
    }

    @Test
    fun `an interrupted run whose unit cannot be stopped reports it and still passes the interrupt on`() {
        doAnswer { throw InterruptedException("Ctrl-C") }
            .whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), argThat { contains("systemd-run") }, any(), any())
        doAnswer { throw IllegalArgumentException("db0 has no instance ID") }
            .whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), argThat { contains("systemctl stop") }, any(), any())

        assertThatThrownBy {
            ExecRun()
                .apply {
                    command = listOf("sleep 120")
                    unitNameOverride = "qa-sleep"
                    hosts.hostList = "db0"
                }.execute()
        }.isInstanceOf(InterruptedException::class.java)

        val events = (getKoin().get<OutputHandler>() as BufferedOutputHandler).messages.joinToString("\n")
        assertThat(events).contains("db0: command failed: could not stop edl-exec-qa-sleep: db0 has no instance ID")
    }

    /** The stop runs without streaming, so systemctl's reason reaches the user only through the report. */
    @Test
    fun `a stop that leaves the unit running reports systemctl's reason`() {
        doAnswer { throw InterruptedException("Ctrl-C") }
            .whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), argThat { contains("systemd-run") }, any(), any())
        doAnswer {
            throw RemoteCommandFailedException(
                command = "systemctl stop",
                stdout = "",
                stderr = "Failed to stop edl-exec-qa-sleep.service: Access denied",
                summary = "Remote command failed (1)",
            )
        }.whenever(mockRemoteOps)
            .executeRemotely(eq(dbHosts[0].toHost()), argThat { contains("systemctl stop") }, any(), any())

        assertThatThrownBy {
            ExecRun()
                .apply {
                    command = listOf("sleep 120")
                    unitNameOverride = "qa-sleep"
                    hosts.hostList = "db0"
                }.execute()
        }.isInstanceOf(InterruptedException::class.java)

        val events = (getKoin().get<OutputHandler>() as BufferedOutputHandler).messages.joinToString("\n")
        assertThat(events).contains("could not stop edl-exec-qa-sleep: Remote command failed (1)")
        assertThat(events).contains("Failed to stop edl-exec-qa-sleep.service: Access denied")
    }
}
