package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.KitStoreVariables
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** [KitProcessEnvironment] is the one launch seam every kit process goes through. */
internal class KitProcessEnvironmentTest {
    @TempDir
    lateinit var workspace: File

    private val kitStore = KitStore { _, kitName -> storeFor(kitName) }
    private val environment = KitProcessEnvironment(ToolWrapperInstaller(), kitStore)
    private val state = ClusterState(name = "lab")
    private val kubeconfig: File get() = File(workspace, Constants.K3s.LOCAL_KUBECONFIG)
    private val bin: File get() = File(workspace, Constants.ToolWrappers.DIRECTORY)

    @BeforeEach
    fun writeKubeconfig() {
        kubeconfig.writeText("apiVersion: v1\nkind: Config\n")
    }

    @Test
    fun `PATH starts with the workspace bin followed by the PATH the builder inherited`() {
        val builder = ProcessBuilder("true").also { it.environment()["PATH"] = "/opt/tools:/usr/bin" }

        environment.applyTo(builder, workspace, emptyMap(), state, KIT)

        assertThat(builder.environment()["PATH"]).isEqualTo("${bin.absolutePath}${File.pathSeparator}/opt/tools:/usr/bin")
    }

    @Test
    fun `KUBECONFIG is the absolute workspace kubeconfig whatever the variables hold`() {
        val builder = ProcessBuilder("true")

        environment.applyTo(builder, workspace, mapOf("KUBECONFIG" to "kubeconfig", "CLUSTER_NAME" to "lab"), state, KIT)

        assertThat(builder.environment()["KUBECONFIG"]).isEqualTo(kubeconfig.absolutePath)
        assertThat(builder.environment()["CLUSTER_NAME"]).isEqualTo("lab")
    }

    @Test
    fun `a PATH in the variables does not displace the wrappers`() {
        val builder = ProcessBuilder("true").also { it.environment()["PATH"] = "/usr/bin" }

        environment.applyTo(builder, workspace, mapOf("PATH" to "/elsewhere"), state, KIT)

        assertThat(builder.environment()["PATH"]).startsWith(bin.absolutePath + File.pathSeparator)
    }

    @Test
    fun `a missing kubeconfig fails before anything is written or started`() {
        kubeconfig.delete()

        assertThatThrownBy { environment.applyTo(ProcessBuilder("true"), workspace, emptyMap(), state, KIT) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(kubeconfig.absolutePath)

        assertThat(bin).doesNotExist()
    }

    @Test
    fun `the wrappers exist afterwards`() {
        environment.applyTo(ProcessBuilder("true"), workspace, emptyMap(), state, KIT)

        assertThat(bin.list()).containsExactlyInAnyOrderElementsOf(
            Constants.ToolWrappers.WRAPPED_TOOLS + Constants.ToolWrappers.TUNNEL_SCRIPT + Constants.ToolWrappers.KIT_LIBRARY +
                Constants.ToolWrappers.MARKER,
        )
    }

    @Test
    fun `EDL_KIT_LIB holds the absolute path of the workspace kit library, which exists`() {
        val builder = ProcessBuilder("true")

        environment.applyTo(builder, workspace, mapOf(Constants.Kit.LIBRARY_ENV to "elsewhere.sh"), state, KIT)

        val library = File(bin, Constants.ToolWrappers.KIT_LIBRARY)
        assertThat(builder.environment()[Constants.Kit.LIBRARY_ENV]).isEqualTo(library.absolutePath)
        assertThat(library).isFile()
    }

    @Test
    fun `the launched process runs the wrapper when it calls kubectl`() {
        val builder = ProcessBuilder("/bin/sh", "-c", "command -v kubectl")

        val process = environment.applyTo(builder, workspace, emptyMap(), state, KIT).start()

        assertThat(
            process.inputStream
                .bufferedReader()
                .readText()
                .trim(),
        ).isEqualTo(File(bin, "kubectl").absolutePath)
        assertThat(process.waitFor()).isZero()
    }

    @Test
    fun `every STORE variable reaches the process with the store's value for the kit, over any the variables hold`() {
        val builder = ProcessBuilder("true")

        environment.applyTo(builder, workspace, mapOf(KitStoreVariables.URL to "stale"), state, KIT)

        val expected = storeFor(KIT).toMap()
        assertThat(expected.keys).isEqualTo(KitStoreVariables.NAMES)
        assertThat(builder.environment()).containsAllEntriesOf(expected)
    }

    private fun storeFor(kitName: String) =
        KitStoreVariables(
            scheme = "mem",
            bucket = "data",
            prefix = "$kitName/",
            url = "mem://data/$kitName/",
            backupBucket = "acct",
            backupPrefix = "$kitName-backups/",
            backupUrl = "mem://acct/$kitName-backups/",
            endpoint = "mem://",
            region = "r1",
            credentials = KitStoreVariables.NODE_IDENTITY,
        )

    private companion object {
        const val KIT = "mydb"
    }
}
