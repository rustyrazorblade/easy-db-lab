package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.providers.ssh.DirectSshRoute
import com.rustyrazorblade.easydblab.proxy.EnvScriptWriter
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.proxy.WorkspaceShellTools
import kotlinx.serialization.SerializationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.mock
import java.io.File

/**
 * [ProxyGate] starts the tunnel before a [RequiresProxy] command. A command that tolerates the
 * failure gets it recorded and runs; any other command fails with it. The state file cannot be
 * read, so `ensureTunnel` fails without reaching the mocked proxy service.
 */
class ProxyGateTest {
    @TempDir
    lateinit var workspace: File

    @RequiresProxy(tolerateFailure = true)
    private class Tolerant

    @RequiresProxy
    private class Intolerant

    private lateinit var preflight: ProxyPreflight

    @BeforeEach
    fun unreadableState() {
        File(workspace, "state.json").writeText("{")
        preflight =
            ProxyPreflight(
                ClusterStateManager(File(workspace, "state.json"), awsStateFormat()),
                mock(),
                WorkspaceShellTools(ToolWrapperInstaller(), EnvScriptWriter(DirectSshRoute(22))),
                workspace,
            )
    }

    /** Control: rethrow in the tolerant branch; the check then fails. */
    @Test
    fun `a tolerant command's tunnel failure is recorded and the command goes on`() {
        val annotations = Tolerant::class.annotations

        assertThat(ProxyGate(preflight).check(callFor(annotations))).isNull()

        assertThat(preflight.failure())
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("Cannot parse the cluster state")
    }

    /** Control: record the failure in the intolerant branch too; `failure()` is then set. */
    @Test
    fun `an intolerant command's failure propagates and records nothing`() {
        val annotations = Intolerant::class.annotations

        assertThatThrownBy { ProxyGate(preflight).check(callFor(annotations)) }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("Cannot parse the cluster state")

        assertThat(preflight.failure()).isNull()
    }

    @Test
    fun `applies is false without the annotation`() {
        assertThat(ProxyGate(preflight).applies(emptyList())).isFalse()
        assertThat(ProxyGate(preflight).applies(Intolerant::class.annotations)).isTrue()
    }
}
