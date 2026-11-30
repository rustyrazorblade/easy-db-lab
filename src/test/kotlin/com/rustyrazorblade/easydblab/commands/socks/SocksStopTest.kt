package com.rustyrazorblade.easydblab.commands.socks

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.Constants
import com.rustyrazorblade.easydblab.Context
import com.rustyrazorblade.easydblab.configuration.NetworkMode
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.proxy.FakeTunnelProcess
import com.rustyrazorblade.easydblab.proxy.ProcessSocksProxyService
import com.rustyrazorblade.easydblab.proxy.ProxyConstants
import com.rustyrazorblade.easydblab.proxy.ProxyEnv
import com.rustyrazorblade.easydblab.proxy.ProxyEnvFile
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import com.rustyrazorblade.easydblab.proxy.TunnelProcessControl
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import java.io.File
import java.time.Duration

/**
 * `socks stop` ends the tunnel recorded in the workspace and leaves the cluster alone. The process
 * lookup sees only [process], because a test cannot start a real `ssh -N -D`.
 */
@ResourceLock(ProxyConstants.PORT_PROPERTY)
class SocksStopTest : BaseKoinTest() {
    private val events = mutableListOf<Event>()
    private var process: FakeTunnelProcess? = null

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single { ProxyEnvFile(get<Context>().workingDirectory) }
                single<SocksProxyService> {
                    ProcessSocksProxyService(
                        get(),
                        { _, _, _ -> false },
                        get(),
                        envFile = get(),
                        tunnelProcesses =
                            TunnelProcessControl(
                                lookup = { pid -> process?.takeIf { it.pid == pid }?.handle },
                                stopWait = Duration.ofMillis(50),
                            ),
                    )
                }
            },
        )

    @BeforeEach
    fun captureEvents() {
        get<EventBus>().addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    events += envelope.event
                }

                override fun close() = Unit
            },
        )
    }

    @AfterEach
    fun clearPort() {
        System.clearProperty(ProxyConstants.PORT_PROPERTY)
    }

    @Test
    fun `stops the tunnel and removes its port, keeping the Tailscale flag`() {
        val tunnel = FakeTunnelProcess.tunnelScript(PID, PORT, sshConfig()).also { process = it }
        val stateFile = recordTunnel()
        val envFile = recordedEnv()
        System.setProperty(ProxyConstants.PORT_PROPERTY, "$PORT")

        SocksStop().call()

        assertThat(tunnel.handle.isAlive).isFalse()
        assertThat(stateFile).doesNotExist()
        assertThat(envFile.read()).isEqualTo(ProxyEnv(networkMode = NetworkMode.Socks, tunnel = null))
        assertThat(System.getProperty(ProxyConstants.PORT_PROPERTY)).isNull()
        assertThat(events).containsExactly(Event.Proxy.TunnelStopped(PID.toInt()))
    }

    @Test
    fun `a tunnel that will not stop fails the command and stays recorded`() {
        process = FakeTunnelProcess.tunnelScript(PID, PORT, sshConfig(), endsOnSignal = false)
        val stateFile = recordTunnel()
        val envFile = recordedEnv()

        assertThatThrownBy { SocksStop().call() }.isInstanceOf(CommandFailedException::class.java)

        assertThat(stateFile).exists()
        assertThat(envFile.read().tunnel?.port).isEqualTo(PORT)
        assertThat(events).containsExactly(Event.Proxy.TunnelStopFailed(PID.toInt()))
    }

    @Test
    fun `a recorded PID that is gone is reported as no tunnel, and the stale record goes`() {
        val stateFile = recordTunnel()
        val envFile = recordedEnv()

        SocksStop().call()

        assertThat(stateFile).doesNotExist()
        assertThat(envFile.read()).isEqualTo(ProxyEnv(networkMode = NetworkMode.Socks, tunnel = null))
        assertThat(events).containsExactly(Event.Proxy.NoTunnelRunning)
    }

    @Test
    fun `with nothing recorded it says so and still removes a stale port`() {
        val envFile = recordedEnv()

        SocksStop().call()

        assertThat(envFile.read()).isEqualTo(ProxyEnv(networkMode = NetworkMode.Socks, tunnel = null))
        assertThat(events).containsExactly(Event.Proxy.NoTunnelRunning)
    }

    private fun sshConfig() = File(context.workingDirectory, "sshConfig").absolutePath

    private fun recordedEnv() =
        ProxyEnvFile(context.workingDirectory).apply {
            recordNetworkMode(NetworkMode.Socks)
            recordTunnel(PORT, ProcessHandle.current().pid())
        }

    private fun recordTunnel(): File =
        File(context.workingDirectory, Constants.Vpc.SOCKS5_PROXY_STATE_FILE).apply {
            writeText(
                """
                {
                  "pid": $PID,
                  "port": $PORT,
                  "controlHost": "control0",
                  "controlIP": "10.0.1.5",
                  "clusterName": "test",
                  "startTime": "2026-10-09T10:30:00Z",
                  "sshConfig": "${sshConfig()}"
                }
                """.trimIndent(),
            )
        }

    private companion object {
        const val PID = 4242L
        const val PORT = 41234
    }
}
